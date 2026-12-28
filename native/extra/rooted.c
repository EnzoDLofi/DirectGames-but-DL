/* Starts a program where it finds a /proc of its own, on a phone with root (native/fexlinux/README.md).
 *
 *   libdgrooted.so PROGRAM ARGUMENTS...      by the app: hands itself to root, with its surroundings in a file
 *   libdgrooted.so --root UID FILE           by root: new mounts, a new /proc in them, then the app's user again
 *
 * Android's /proc shows an app its own processes only. Easy Anti-Cheat wants to see all there are, and gets just
 * that: nothing is answered for it. Outside of these mounts nothing changes; if they are not sealed, nothing starts.
 * PROGRAM runs with the app's user and groups and without any right of root. */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <grp.h>
#include <sched.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mount.h>
#include <sys/prctl.h>
#include <sys/stat.h>
#include <signal.h>
#include <sys/wait.h>
#include <unistd.h>

extern char **environ;

static int fail( const char *what ) { fprintf( stderr, "dgrooted: %s: %s\n", what, strerror( errno ) ); return 111; }

static int shared( void )
{
    FILE *f = fopen( "/proc/self/mountinfo", "r" );
    char *line = NULL;
    size_t size = 0;
    int n = 0;
    if (!f) return -1;
    while (getline( &line, &size, f ) > 0) if (strstr( line, " shared:" ) || strstr( line, " master:" )) n++;
    free( line );
    fclose( f );
    return n;
}

/* The file: folder, number of arguments, the arguments, the variables; each ends with a zero. */
static int as_root( int uid, const char *file )
{
    struct stat st;
    int fd = open( file, O_RDONLY | O_CLOEXEC | O_NOFOLLOW ), count, i;
    char *text, *at, *end, *folder, **args, **vars;
    gid_t groups[] = { uid, 1015, 1023, 1078, 1079, 3003, 9997, uid - 10000 + 50000 };

    if (uid < 10000 || uid > 19999) { errno = EINVAL; return fail( "user" ); }
    if (fd < 0 || fstat( fd, &st ) || !(text = malloc( st.st_size + 1 ))) return fail( "start file" );
    if (st.st_uid != (uid_t)uid || read( fd, text, st.st_size ) != st.st_size) { errno = EPERM; return fail( "start file" ); }
    unlink( file );
    end = text + st.st_size;
    *end = 0;
    folder = text;
    at = folder + strlen( folder ) + 1;
    count = at < end ? atoi( at ) : 0;
    if (count < 1 || count > 4096) { errno = EINVAL; return fail( "start file" ); }
    at += strlen( at ) + 1;
    args = calloc( count + 1, sizeof(*args) );
    for (i = 0; i < count && at < end; i++, at += strlen( at ) + 1) args[i] = at;
    if (i < count) { errno = EINVAL; return fail( "start file" ); }
    vars = calloc( (end - at) / 2 + 2, sizeof(*vars) );
    for (i = 0; at < end; at += strlen( at ) + 1) if (*at) vars[i++] = at;

    if (unshare( CLONE_NEWNS )) return fail( "mounts of its own" );
    if (mount( NULL, "/", NULL, MS_REC | MS_PRIVATE, NULL )) return fail( "sealing" );
    if (shared()) { errno = EBUSY; return fail( "not sealed" ); }
    if (umount2( "/proc", MNT_DETACH )) return fail( "/proc" );
    if (mount( "proc", "/proc", "proc", MS_NOSUID | MS_NODEV | MS_NOEXEC, NULL )) return fail( "new /proc" );

    /* Root ends here, and does not come back by a program that would bring it. */
    if (prctl( PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0 )) return fail( "no new rights" );
    if (setgroups( sizeof(groups) / sizeof(*groups), groups ) || setresgid( uid, uid, uid ) || setresuid( uid, uid, uid )) return fail( "the app's user" );
    if (!setuid( 0 )) { errno = EPERM; return fail( "still root" ); }
    prctl( PR_SET_DUMPABLE, 1 );
    if (*folder && chdir( folder )) return fail( folder );
    execve( args[0], args, vars );
    return fail( args[0] );
}

static volatile pid_t child;
static void hand_on( int signal ) { if (child > 0) kill( child, signal ); }

static int put( FILE *f, const char *s ) { return fwrite( s, 1, strlen( s ) + 1, f ) == strlen( s ) + 1; }

int main( int argc, char **argv )
{
    static const char *places[] = { "/system/bin/su", "/product/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/ksu/bin/su", "/system_ext/bin/su", "/vendor/bin/su" };
    char self[4096], file[4096], folder[4096], command[9000];
    const char *temp = getenv( "TMPDIR" );
    ssize_t n;
    FILE *f;
    int fd, i, ok;

    if (argc == 4 && !strcmp( argv[1], "--root" )) return as_root( atoi( argv[2] ), argv[3] );
    if (argc < 2 || !temp) { errno = EINVAL; return fail( "start" ); }
    if ((n = readlink( "/proc/self/exe", self, sizeof(self) - 1 )) < 0) return fail( "own name" );
    self[n] = 0;
    if (!getcwd( folder, sizeof(folder) )) folder[0] = 0;
    snprintf( file, sizeof(file), "%s/start-XXXXXX", temp );
    if ((fd = mkostemp( file, O_CLOEXEC )) < 0 || !(f = fdopen( fd, "w" ))) return fail( file );
    ok = put( f, folder ) && fprintf( f, "%d", argc - 1 ) > 0 && fputc( 0, f ) != EOF;
    for (i = 1; i < argc; i++) ok = ok && put( f, argv[i] );
    for (i = 0; environ[i]; i++) ok = ok && put( f, environ[i] );
    if (fclose( f ) || !ok) { unlink( file ); return fail( file ); }
    if (strchr( self, '\'' ) || strchr( file, '\'' )) { errno = EINVAL; return fail( "names" ); }
    snprintf( command, sizeof(command), "exec '%s' --root %d '%s'", self, (int)getuid(), file );
    clearenv();
    setenv( "PATH", "/product/bin:/system/bin:/system/xbin:/data/adb/ksu/bin", 1 );
    /* Somebody has to remove the file when root says no. */
    signal( SIGTERM, hand_on );
    signal( SIGINT, hand_on );
    if (!(child = fork()))
    {
        for (i = 0; i < (int)(sizeof(places) / sizeof(*places)); i++) execl( places[i], "su", "-c", command, NULL );
        execlp( "su", "su", "-c", command, NULL );
        _exit( fail( "this phone has no root" ) );
    }
    if (child < 0) { unlink( file ); return fail( "start" ); }
    while (waitpid( child, &ok, 0 ) < 0 && errno == EINTR) continue;
    unlink( file );
    return WIFEXITED( ok ) ? WEXITSTATUS( ok ) : 128 + WTERMSIG( ok );
}
