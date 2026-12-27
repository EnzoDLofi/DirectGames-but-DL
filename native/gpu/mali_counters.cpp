// Mali GPU usage and clock from the GPU's own hardware counters, via /dev/mali0.
// From WinlatorMali (GunaCharanTeja, f5a8e92 + 82fada3, MIT) and its successor Orion (GPL-3.0; steadier clock); JNI
// names changed for this package. Newer drivers have done away with that reader: for them the way of Arm's
// libGPUCounters (MIT), "kinstr_prfcnt". What was tried and where it stopped is kept for the log.
// The Java side (widget/MaliGpuCounters) only calls in on a CSF-generation Mali, see there.
//
// Vendors (e.g. MediaTek on ColorOS) block every sysfs path for GPU load/clock from ordinary apps, but
// /dev/mali0 is world-accessible because every app's GPU driver needs it, and the kbase driver's
// hardware-counter reader needs no privilege. "GPU active cycles" divided by the cycles available in
// the interval gives usage; the GPU cycle counter read over a short window gives the current clock.
// Structures and ioctl numbers follow the kbase r44p1 uapi headers.
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <poll.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <unistd.h>

namespace {

constexpr uint32_t KBASE_IOCTL_TYPE = 0x80;
struct VersionCheck { uint16_t major, minor; };
struct SetFlags { uint32_t create_flags; };
struct GpuProps { uint64_t buffer; uint32_t size; uint32_t flags; };
struct ReaderSetup { uint32_t buffer_count, fe_bm, shader_bm, tiler_bm, mmu_l2_bm; };
union TimeInfo {
    struct { uint32_t request_flags; uint32_t paddings[7]; } in;
    struct { uint64_t sec; uint32_t nsec; uint32_t padding; uint64_t timestamp; uint64_t cycle_counter; } out;
};

#define IOCTL_VERSION_CHECK_CSF _IOWR(KBASE_IOCTL_TYPE, 52, VersionCheck)
#define IOCTL_SET_FLAGS         _IOW(KBASE_IOCTL_TYPE, 1, SetFlags)
#define IOCTL_GET_GPUPROPS      _IOW(KBASE_IOCTL_TYPE, 3, GpuProps)
#define IOCTL_HWCNT_READER      _IOW(KBASE_IOCTL_TYPE, 8, ReaderSetup)
#define IOCTL_TIMEINFO          _IOWR(KBASE_IOCTL_TYPE, 50, TimeInfo)

// Arm's newer reader (libGPUCounters: ioctl/kinstr_prfcnt/types.hpp).
struct EnumInfo { uint32_t item_size, item_count; uint64_t list; };
struct EnumItem { uint16_t type, version; uint32_t pad; uint8_t block, set, pad2[2]; uint16_t instances, values; uint64_t mask[2]; };
struct RequestItem { uint16_t type, version; uint32_t pad; union { struct { uint8_t mode, pad[7]; uint64_t period; } mode; struct { uint8_t block, set, pad[6]; uint64_t mask[2]; } enable; } u; };
union PrfSetup { struct { uint32_t item_count, item_size; uint64_t list; } in; struct { uint32_t item_size, map_size; } out; };
struct Command { uint16_t cmd, pad[3]; uint64_t user; };
struct Access { uint64_t sequence, offset; };
struct Meta {
    uint16_t type, version; uint32_t pad;
    union {
        struct { uint64_t start, stop, seq, user; uint32_t flags, pad; } sample;
        struct { uint32_t domains, pad; uint64_t cycles[4]; } clock;
        struct { uint8_t block, index, set, pad; uint32_t state, offset, pad2; } block;
    } u;
};
static_assert(sizeof(EnumItem) == 32 && sizeof(RequestItem) == 32 && sizeof(Meta) == 48 && sizeof(PrfSetup) == 16, "as the driver has them");
#define IOCTL_PRF_ENUM  _IOWR(KBASE_IOCTL_TYPE, 0x38, EnumInfo)
#define IOCTL_PRF_SETUP _IOWR(KBASE_IOCTL_TYPE, 0x39, PrfSetup)
#define PRF_COMMAND     _IOW(0xBF, 0x0, Command)
#define PRF_GET         _IOR(0xBF, 0x1, Access)
#define PRF_PUT         _IOW(0xBF, 0x10, Access)
constexpr uint16_t REQ_MODE = 0x1000, REQ_ENABLE = 0x1001, META_SAMPLE = 0x2000, META_CLOCK = 0x2001, META_BLOCK = 0x2002;
constexpr uint16_t CMD_START = 1, CMD_SAMPLE = 3;

constexpr uint32_t HWCNT_READER = 0xBE;
struct ReaderCycles { uint64_t top, shader_cores; };
struct ReaderMeta { uint64_t timestamp; uint32_t event_id, buffer_idx; ReaderCycles cycles; };
#define RD_GET_HWVER    _IOR(HWCNT_READER, 0x00, uint32_t)
#define RD_GET_BUF_SIZE _IOR(HWCNT_READER, 0x01, uint32_t)
#define RD_DUMP         _IOW(HWCNT_READER, 0x10, uint32_t)
#define RD_GET_BUFFER   _IOR(HWCNT_READER, 0x20, ReaderMeta)
#define RD_PUT_BUFFER   _IOW(HWCNT_READER, 0x21, ReaderMeta)

constexpr uint32_t TIMEINFO_MONOTONIC = 1u << 0;
constexpr uint32_t TIMEINFO_CYCLES = 1u << 2;
constexpr uint32_t BUFFER_COUNT = 4;

struct Reader {
    int fd = -1;
    int rfd = -1;
    uint8_t *map = nullptr;
    uint32_t bufSize = 0;
    int activeIndex = 4;     // front-end block "GPU active cycles" on CSF GPUs
    double maxMhz = 0;
    double lastMhz = 0;      // the last clock that read in range
    bool newer = false;      // Arm's newer reader
    uint32_t metaSize = 0;
    uint64_t prevTimestamp = 0;
};

char said[600];
void say(const char *form, ...) {
    size_t n = strlen(said);
    if (n + 8 >= sizeof(said)) return;
    if (n) { memcpy(said + n, "; ", 3); n += 2; }
    va_list a;
    va_start(a, form);
    vsnprintf(said + n, sizeof(said) - n, form, a);
    va_end(a);
}

uint64_t readMaxFreqKhz(int fd) {
    GpuProps props = {0, 0, 0};
    int need = ioctl(fd, IOCTL_GET_GPUPROPS, &props);
    if (need <= 0 || need > 65536) return 0;
    uint8_t *buf = static_cast<uint8_t *>(malloc(need));
    if (!buf) return 0;
    props.buffer = reinterpret_cast<uintptr_t>(buf);
    props.size = need;
    int got = ioctl(fd, IOCTL_GET_GPUPROPS, &props);
    uint64_t khz = 0;
    for (int off = 0; off + 4 <= got;) {
        uint32_t key;
        memcpy(&key, buf + off, 4);
        off += 4;
        int size = 1 << (key & 3);
        if (off + size > got) break;
        uint64_t value = 0;
        memcpy(&value, buf + off, size);
        off += size;
        if ((key >> 2) == 6) khz = value;  // KBASE_GPUPROP_GPU_FREQ_KHZ_MAX
    }
    free(buf);
    return khz;
}

// Current clock from the GPU cycle counter over one short window. The counter only runs while the GPU is
// powered, so a window with idle time in it reads low, and one that was idle throughout reads as nonsense.
double readWindowMhz(int fd) {
    TimeInfo a{}, b{};
    a.in.request_flags = b.in.request_flags = TIMEINFO_MONOTONIC | TIMEINFO_CYCLES;
    if (ioctl(fd, IOCTL_TIMEINFO, &a) != 0) return -1;
    usleep(1000);
    if (ioctl(fd, IOCTL_TIMEINFO, &b) != 0) return -1;
    double dtNs = static_cast<double>(b.out.sec - a.out.sec) * 1e9 + (static_cast<double>(b.out.nsec) - a.out.nsec);
    if (dtNs <= 0 || b.out.cycle_counter <= a.out.cycle_counter) return -1;
    return static_cast<double>(b.out.cycle_counter - a.out.cycle_counter) / dtNs * 1000.0;
}

// The highest of a few windows spread over some milliseconds: the one the GPU was busy through shows its
// real clock. -1 when none of them gave a value in range.
double readClockMhz(int fd, double maxMhz) {
    double best = -1;
    for (int i = 0; i < 4; i++) {
        if (i > 0) usleep(2000);
        double mhz = readWindowMhz(fd);
        if (mhz >= 50.0 && mhz <= maxMhz * 1.05 && mhz > best) best = mhz;
    }
    return best;
}

void closeReader(Reader *r) {
    if (!r) return;
    if (r->map) munmap(r->map, static_cast<size_t>(r->bufSize) * (r->newer ? 1 : BUFFER_COUNT));
    if (r->rfd >= 0) close(r->rfd);
    if (r->fd >= 0) close(r->fd);
    delete r;
}

bool openOlder(Reader *r) {
    ReaderSetup setup = {BUFFER_COUNT, 0xffffffff, 0, 0, 0};
    r->rfd = ioctl(r->fd, IOCTL_HWCNT_READER, &setup);
    if (r->rfd < 0) { say("older reader: error %d", errno); return false; }
    uint32_t hwver = 0;
    // Counter layout (front-end block first, 4-byte values) is only known for the v5 format.
    if (ioctl(r->rfd, RD_GET_HWVER, &hwver) != 0 || hwver != 5 ||
        ioctl(r->rfd, RD_GET_BUF_SIZE, &r->bufSize) != 0 || r->bufSize < 64 * 4) {
        say("older reader: format %u, %u bytes", hwver, r->bufSize);
        return false;
    }
    void *map = mmap(nullptr, static_cast<size_t>(r->bufSize) * BUFFER_COUNT, PROT_READ, MAP_PRIVATE, r->rfd, 0);
    if (map == MAP_FAILED) { say("older reader: memory, error %d", errno); return false; }
    r->map = static_cast<uint8_t *>(map);
    say("older reader works");
    return true;
}

bool openNewer(Reader *r) {
    if (r->rfd >= 0) { close(r->rfd); r->rfd = -1; }
    r->bufSize = 0;
    EnumInfo info{};
    if (ioctl(r->fd, IOCTL_PRF_ENUM, &info) != 0) { say("newer reader: error %d", errno); return false; }
    if (info.item_size < 32 || info.item_size > 256 || info.item_count == 0 || info.item_count > 256) { say("newer reader: %u entries of %u bytes", info.item_count, info.item_size); return false; }
    uint8_t *list = static_cast<uint8_t *>(calloc(info.item_count, info.item_size));
    if (!list) return false;
    info.list = reinterpret_cast<uintptr_t>(list);
    int got = ioctl(r->fd, IOCTL_PRF_ENUM, &info);
    bool front = false;
    for (uint32_t i = 0; got == 0 && i < info.item_count; i++) {
        EnumItem e;
        memcpy(&e, list + static_cast<size_t>(i) * info.item_size, sizeof(e));
        if (e.type == 0 && e.block == 0 && e.set == 0 && e.values > 0) { front = true; say("newer reader: front end with %u values, counters %llx", e.values, static_cast<unsigned long long>(e.mask[0])); }
    }
    free(list);
    if (!front) { say("newer reader: no front end among %u, error %d", info.item_count, got ? errno : 0); return false; }

    RequestItem ask[3];
    memset(ask, 0, sizeof(ask));
    ask[0].type = REQ_MODE;  // by hand, primary set
    ask[1].type = REQ_ENABLE;
    ask[1].u.enable.mask[0] = 1ull << r->activeIndex;
    PrfSetup setup{};
    setup.in.item_count = 3;
    setup.in.item_size = sizeof(RequestItem);
    setup.in.list = reinterpret_cast<uintptr_t>(ask);
    r->rfd = ioctl(r->fd, IOCTL_PRF_SETUP, &setup);
    if (r->rfd < 0) { say("newer reader: setup, error %d", errno); return false; }
    r->metaSize = setup.out.item_size;
    r->bufSize = setup.out.map_size;
    if (r->metaSize < sizeof(Meta) || r->bufSize < r->metaSize || r->bufSize > (64u << 20)) { say("newer reader: %u bytes an entry, %u in all", r->metaSize, r->bufSize); return false; }
    void *map = mmap(nullptr, r->bufSize, PROT_READ, MAP_PRIVATE, r->rfd, 0);
    if (map == MAP_FAILED) { say("newer reader: memory, error %d", errno); return false; }
    r->map = static_cast<uint8_t *>(map);
    r->newer = true;
    Command c{};
    c.cmd = CMD_START;
    if (ioctl(r->rfd, PRF_COMMAND, &c) != 0) { say("newer reader: start, error %d", errno); return false; }
    say("newer reader works");
    return true;
}

Reader *openReader() {
    said[0] = 0;
    Reader *r = new Reader();
    r->fd = open("/dev/mali0", O_RDWR | O_CLOEXEC);
    if (r->fd < 0) { say("the chip cannot be opened, error %d", errno); closeReader(r); return nullptr; }

    // CSF GPUs only (Mali-G310/G510/G610/G615/G710/G715/G720 and newer). On a job-manager driver this
    // ioctl is a reserved no-op that fails. Job-manager GPUs (G52/G57/G76/G77/G78...) are skipped: on old
    // MediaTek Bifrost kernels the counter reader or time-info ioctls reboot the phone (Helio G95 report).
    VersionCheck csf = {1, 20};
    if (ioctl(r->fd, IOCTL_VERSION_CHECK_CSF, &csf) != 0) { say("version, error %d", errno); closeReader(r); return nullptr; }
    say("version %u.%u", csf.major, csf.minor);

    SetFlags flags = {0};
    if (ioctl(r->fd, IOCTL_SET_FLAGS, &flags) != 0) { say("flags, error %d", errno); closeReader(r); return nullptr; }

    r->maxMhz = readMaxFreqKhz(r->fd) / 1000.0;
    if (r->maxMhz <= 0) { say("no highest clock, error %d", errno); closeReader(r); return nullptr; }
    say("up to %.0f MHz", r->maxMhz);
    if (!openOlder(r) && !openNewer(r)) { closeReader(r); return nullptr; }
    return r;
}

// Busy cycles since the last sample, and what they compare to. False: reading failed.
bool sampleOlder(Reader *r, double *active, double *seconds, double *clock) {
    if (ioctl(r->rfd, RD_DUMP, 0) != 0) return false;
    ReaderMeta meta{};
    if (ioctl(r->rfd, RD_GET_BUFFER, &meta) != 0) return false;
    if (meta.buffer_idx >= BUFFER_COUNT) return false;
    *active = reinterpret_cast<const uint32_t *>(r->map + static_cast<size_t>(meta.buffer_idx) * r->bufSize)[r->activeIndex];
    ioctl(r->rfd, RD_PUT_BUFFER, &meta);
    *clock = readClockMhz(r->fd, r->maxMhz);
    *seconds = r->prevTimestamp != 0 && meta.timestamp > r->prevTimestamp ? (meta.timestamp - r->prevTimestamp) / 1e9 : 0;
    r->prevTimestamp = meta.timestamp;
    return true;
}

bool sampleNewer(Reader *r, double *active, double *seconds, double *clock) {
    Command c{};
    c.cmd = CMD_SAMPLE;
    if (ioctl(r->rfd, PRF_COMMAND, &c) != 0) { say("sample, error %d", errno); return false; }
    pollfd p = {r->rfd, POLLIN, 0};
    if (poll(&p, 1, 200) != 1) { say("no sample came"); return false; }
    Access at{};
    if (ioctl(r->rfd, PRF_GET, &at) != 0) { say("getting the sample, error %d", errno); return false; }
    double cycles = 0;
    uint64_t ns = 0;
    bool found = false;
    for (uint64_t off = at.offset, n = 0; n < 512 && off + sizeof(Meta) <= r->bufSize; off += r->metaSize, n++) {
        Meta m;
        memcpy(&m, r->map + off, sizeof(m));
        if (m.type == 0) break;
        if (m.type == META_SAMPLE && m.u.sample.stop > m.u.sample.start) ns = m.u.sample.stop - m.u.sample.start;
        if (m.type == META_CLOCK && m.u.clock.domains > 0) cycles = static_cast<double>(m.u.clock.cycles[0]);
        if (m.type == META_BLOCK && m.u.block.block == 0 && m.u.block.set == 0 && !found && m.u.block.offset + 8ull * (r->activeIndex + 1) <= r->bufSize) {
            uint64_t v;
            memcpy(&v, r->map + m.u.block.offset + 8 * r->activeIndex, 8);
            *active = static_cast<double>(v);
            found = true;
        }
    }
    ioctl(r->rfd, PRF_PUT, &at);
    if (!found) { say("a sample without the front end"); return false; }
    *seconds = ns / 1e9;
    // How far the chip's clock ran in that time, whether it was busy or not.
    double mhz = ns > 0 ? cycles / ns * 1000.0 : -1;
    *clock = mhz >= 50.0 && mhz <= r->maxMhz * 1.05 ? mhz : readClockMhz(r->fd, r->maxMhz);
    return true;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_winlator_star_widget_MaliGpuCounters_nativeOpen(JNIEnv *, jclass) {
    return reinterpret_cast<jlong>(openReader());
}

// out[0] = usage percent (or -1 until two samples exist), out[1] = clock in MHz (or -1 if not trustworthy).
JNIEXPORT jboolean JNICALL
Java_com_winlator_star_widget_MaliGpuCounters_nativeSample(JNIEnv *env, jclass, jlong handle, jintArray out) {
    Reader *r = reinterpret_cast<Reader *>(handle);
    if (!r || env->GetArrayLength(out) < 2) return JNI_FALSE;
    double active = 0, seconds = 0, clock = -1;
    if (!(r->newer ? sampleNewer(r, &active, &seconds, &clock) : sampleOlder(r, &active, &seconds, &clock))) return JNI_FALSE;
    if (clock > 0) r->lastMhz = clock;
    jint result[2] = {-1, clock > 0 ? static_cast<jint>(clock + 0.5) : -1};
    if (seconds > 0) {
        // Usage against the current clock (what OEM tools report); the last good one, else the max clock.
        double mhz = r->lastMhz > 0 ? r->lastMhz : r->maxMhz;
        double usage = active / (mhz * 1e6 * seconds) * 100.0;
        result[0] = static_cast<jint>(usage < 0 ? 0 : usage > 100 ? 100 : usage + 0.5);
    }
    env->SetIntArrayRegion(out, 0, 2, result);
    return JNI_TRUE;
}

// What was tried, for the log.
JNIEXPORT jstring JNICALL
Java_com_winlator_star_widget_MaliGpuCounters_nativeSaid(JNIEnv *env, jclass) { return env->NewStringUTF(said); }

JNIEXPORT void JNICALL
Java_com_winlator_star_widget_MaliGpuCounters_nativeClose(JNIEnv *, jclass, jlong handle) {
    closeReader(reinterpret_cast<Reader *>(handle));
}

}
