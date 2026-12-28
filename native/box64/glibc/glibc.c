/* What programs made for a usual Linux expect from its C library and Android's does not have. An x86-64
 * library that Box64 loads ahead of others; the rest they find in Android's. One locale, "C". */
typedef unsigned long size_t;
typedef int wchar_t_;
typedef struct locale { void *parts[13]; const unsigned short *ctype_b; const int *lower, *upper; const char *names[13]; } *locale_t;

extern int *__errno(void);
extern double strtod(const char *, char **);
extern float strtof(const char *, char **);
extern size_t strftime(char *, size_t, const char *, const void *);
extern size_t wcsftime(wchar_t_ *, size_t, const wchar_t_ *, const void *);
extern void abort(void);
extern int dprintf(int, const char *, ...);

enum { UPPER = 0x100, LOWER = 0x200, ALPHA = 0x400, DIGIT = 0x800, XDIGIT = 0x1000, SPACE = 0x2000, PRINT = 0x4000, GRAPH = 0x8000, BLANK = 1, CNTRL = 2, PUNCT = 4, ALNUM = 8 };
static unsigned short kinds[384];
static int lowers[384], uppers[384];
static struct locale c_locale;

static unsigned short kind(int c) {
    unsigned short k = 0;
    if (c < 0 || c > 127) return 0;
    int up = c >= 'A' && c <= 'Z', low = c >= 'a' && c <= 'z', digit = c >= '0' && c <= '9';
    if (up) k |= UPPER | ALPHA;
    if (low) k |= LOWER | ALPHA;
    if (digit) k |= DIGIT;
    if (up || low || digit) k |= ALNUM;
    if (digit || (c >= 'A' && c <= 'F') || (c >= 'a' && c <= 'f')) k |= XDIGIT;
    if (c == ' ' || (c >= 9 && c <= 13)) k |= SPACE;
    if (c == ' ' || c == 9) k |= BLANK;
    if (c < 32 || c == 127) k |= CNTRL;
    if (c >= 32 && c < 127) k |= PRINT;
    if (c > 32 && c < 127) { k |= GRAPH; if (!(k & ALNUM)) k |= PUNCT; }
    return k;
}
__attribute__((constructor)) static void fill(void) {
    for (int i = 0; i < 384; i++) {
        int c = i - 128;
        kinds[i] = kind(c);
        lowers[i] = c >= 'A' && c <= 'Z' ? c + 32 : c;
        uppers[i] = c >= 'a' && c <= 'z' ? c - 32 : c;
    }
    c_locale.ctype_b = kinds + 128; c_locale.lower = lowers + 128; c_locale.upper = uppers + 128;
    for (int i = 0; i < 13; i++) c_locale.names[i] = "C";
}
static locale_t ours(void) { if (!c_locale.ctype_b) fill(); return &c_locale; }

/* The tables of a thread's letters; here all have the same. */
const unsigned short **__ctype_b_loc(void) { ours(); return &c_locale.ctype_b; }
const int **__ctype_tolower_loc(void) { ours(); return &c_locale.lower; }
const int **__ctype_toupper_loc(void) { ours(); return &c_locale.upper; }
/* Which word of an fd_set a number is in. */
long __fdelt_chk(long fd) { if (fd < 0 || fd >= 1024) { dprintf(2, "a file number that does not fit select: %ld\n", fd); abort(); } return fd / 64; }

int *__errno_location(void) { return __errno(); }
void __assert_fail(const char *what, const char *file, unsigned line, const char *where) { dprintf(2, "%s:%u: %s: %s\n", file ? file : "?", line, where ? where : "?", what ? what : "?"); abort(); }

/* The name of another locale is an error, as on a system that has none installed. */
static int is_c(const char *n) { return !n || !*n || (n[0] == 'C' && (!n[1] || n[1] == '.')) || (n[0] == 'P' && n[1] == 'O' && n[2] == 'S'); }
locale_t __newlocale(int mask, const char *name, locale_t base) { (void)mask; (void)base; return is_c(name) ? ours() : 0; }
void __freelocale(locale_t l) { (void)l; }
locale_t __duplocale(locale_t l) { (void)l; return ours(); }
locale_t __uselocale(locale_t l) { (void)l; return ours(); }

static const char *const times[] = { "Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday",
    "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec", "January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December",
    "AM", "PM", "%a %b %e %H:%M:%S %Y", "%m/%d/%y", "%H:%M:%S", "%I:%M:%S %p" };
char *__nl_langinfo_l(int item, locale_t l) {
    (void)l;
    if (item == 14) return "ANSI_X3.4-1968";
    if (item == 0x10000) return ".";
    if (item >= 0x20000 && item < 0x20000 + (int)(sizeof times / sizeof *times)) return (char *)times[item - 0x20000];
    if (item == 0x50000) return "^[yY]";
    if (item == 0x50001) return "^[nN]";
    if (item == 0x4000f) return "-";
    return "";
}
static int same(const char *a, const char *b) { while (*a && *a == *b) a++, b++; return *a == *b; }
unsigned long __wctype_l(const char *n, locale_t l) {
    (void)l;
    static const struct { const char *name; int k; } all[] = { { "upper", UPPER }, { "lower", LOWER }, { "alpha", ALPHA }, { "digit", DIGIT }, { "xdigit", XDIGIT }, { "space", SPACE }, { "print", PRINT }, { "graph", GRAPH }, { "blank", BLANK }, { "cntrl", CNTRL }, { "punct", PUNCT }, { "alnum", ALNUM } };
    for (unsigned i = 0; i < sizeof all / sizeof *all; i++) if (same(n, all[i].name)) return all[i].k;
    return 0;
}
int __iswctype_l(unsigned c, unsigned long k, locale_t l) { (void)l; return c < 128 ? kind((int)c) & k : 0; }
unsigned __towlower_l(unsigned c, locale_t l) { (void)l; return c >= 'A' && c <= 'Z' ? c + 32 : c; }
unsigned __towupper_l(unsigned c, locale_t l) { (void)l; return c >= 'a' && c <= 'z' ? c - 32 : c; }

double __strtod_l(const char *s, char **e, locale_t l) { (void)l; return strtod(s, e); }
float __strtof_l(const char *s, char **e, locale_t l) { (void)l; return strtof(s, e); }
size_t __strftime_l(char *b, size_t n, const char *f, const void *t, locale_t l) { (void)l; return strftime(b, n, f, t); }
size_t __wcsftime_l(wchar_t_ *b, size_t n, const wchar_t_ *f, const void *t, locale_t l) { (void)l; return wcsftime(b, n, f, t); }
int __strcoll_l(const char *a, const char *b, locale_t l) { (void)l; while (*a && *a == *b) a++, b++; return (unsigned char)*a - (unsigned char)*b; }
int __wcscoll_l(const wchar_t_ *a, const wchar_t_ *b, locale_t l) { (void)l; while (*a && *a == *b) a++, b++; return *a < *b ? -1 : *a > *b; }
size_t __strxfrm_l(char *d, const char *s, size_t n, locale_t l) { (void)l; size_t i = 0; for (; s[i]; i++) if (i + 1 < n) d[i] = s[i]; if (n) d[i < n ? i : n - 1] = 0; return i; }
size_t __wcsxfrm_l(wchar_t_ *d, const wchar_t_ *s, size_t n, locale_t l) { (void)l; size_t i = 0; for (; s[i]; i++) if (i + 1 < n) d[i] = s[i]; if (n) d[i < n ? i : n - 1] = 0; return i; }

/* No translated messages. */
char *gettext(const char *t) { return (char *)t; }
char *dgettext(const char *d, const char *t) { (void)d; return (char *)t; }
char *bindtextdomain(const char *d, const char *at) { (void)d; return (char *)at; }
char *bind_textdomain_codeset(const char *d, const char *set) { (void)d; return (char *)set; }

/* Numbers of 128 bits: only at the precision of a double. */
extern int snprintf(char *, size_t, const char *, ...);
int strfromf128(char *b, size_t n, const char *f, __float128 v) { return snprintf(b, n, f, (double)v); }
__float128 strtof128(const char *s, char **e) { return strtod(s, e); }
