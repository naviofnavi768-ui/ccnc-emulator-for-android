/*
 * Starts QEMU for the app.
 *
 * Java's ProcessBuilder closes every inherited file, but documents chosen by the user
 * exist only as open files: QEMU gets them as descriptors 3, 4, ... and is told about
 * them with -add-fd.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <signal.h>
#include <spawn.h>
#include <stdlib.h>
#include <string.h>
#include <sys/wait.h>
#include <unistd.h>

#define MAX_FILES 8
/* Above every number used in the child, so that no copy overwrites a file still needed. */
#define PARKING_AREA 100
#define MAX_INHERITED 1024

extern char **environ;

static void close_all(int *files, int count)
{
    for (int i = 0; i < count; i++) {
        if (files[i] >= 0) {
            close(files[i]);
        }
    }
}

/* A copy of FD that only this process has, numbered above the child's files. */
static int park(int fd)
{
    return fcntl(fd, F_DUPFD_CLOEXEC, PARKING_AREA);
}

static char **copy_strings(JNIEnv *env, jobjectArray array)
{
    jsize count = (*env)->GetArrayLength(env, array);
    char **copy = calloc((size_t)count + 1, sizeof(char *));

    for (jsize i = 0; copy && i < count; i++) {
        jstring string = (*env)->GetObjectArrayElement(env, array, i);
        const char *bytes = (*env)->GetStringUTFChars(env, string, NULL);

        copy[i] = bytes ? strdup(bytes) : NULL;
        if (bytes) {
            (*env)->ReleaseStringUTFChars(env, string, bytes);
        }
        (*env)->DeleteLocalRef(env, string);
    }
    return copy;
}

static void free_strings(char **strings)
{
    for (char **s = strings; s && *s; s++) {
        free(*s);
    }
    free(strings);
}

static int start(char **argv, const int *child_files, int count, pid_t *pid)
{
    posix_spawn_file_actions_t actions;
    posix_spawnattr_t attributes;
    sigset_t none, defaults;
    int error;

    /* Android reports a program that cannot be started only as exit code 127. */
    if (access(argv[0], X_OK)) {
        return errno;
    }
    sigemptyset(&none);
    sigemptyset(&defaults);
    for (int signal = 1; signal < 32; signal++) {
        /* These two cannot be changed; Android would give up on the whole start. */
        if (signal != SIGKILL && signal != SIGSTOP) {
            sigaddset(&defaults, signal);
        }
    }
    posix_spawn_file_actions_init(&actions);
    posix_spawnattr_init(&attributes);
    /* Android's framework has files of its own open that children would inherit. */
    for (int fd = 3; fd < MAX_INHERITED; fd++) {
        int flags = fcntl(fd, F_GETFD);

        if (flags >= 0 && !(flags & FD_CLOEXEC)) {
            posix_spawn_file_actions_addclose(&actions, fd);
        }
    }
    for (int i = 0; i < count; i++) {
        posix_spawn_file_actions_adddup2(&actions, child_files[i], i);
    }
    /* The Java runtime blocks and handles signals in ways QEMU must not inherit. */
    posix_spawnattr_setsigmask(&attributes, &none);
    posix_spawnattr_setsigdefault(&attributes, &defaults);
    posix_spawnattr_setflags(&attributes, POSIX_SPAWN_SETSIGMASK | POSIX_SPAWN_SETSIGDEF);
    error = posix_spawn(pid, argv[0], &actions, &attributes, argv, environ);
    posix_spawnattr_destroy(&attributes);
    posix_spawn_file_actions_destroy(&actions);
    return error;
}

/*
 * int spawn(String[] argv, int[] files, int[] pipes)
 *
 * Returns the process number, or a negative errno. PIPES receives this side's ends of
 * the child's standard input, output and error. FILES stay open and owned by the caller.
 */
JNIEXPORT jint JNICALL
Java_org_ccncemu_android_vm_NativeProcess_spawn(JNIEnv *env, jclass class, jobjectArray arguments,
                                                jintArray files, jintArray pipes)
{
    int child[3 + MAX_FILES], ours[3] = {-1, -1, -1};
    jsize extra = (*env)->GetArrayLength(env, files);
    jint given[MAX_FILES];
    int count = 0, error = 0;
    pid_t pid = -1;

    (void)class;
    if (extra > MAX_FILES) {
        return -EINVAL;
    }
    (*env)->GetIntArrayRegion(env, files, 0, extra, given);

    for (int i = 0; i < 3 && !error; i++) {
        int ends[2];

        if (pipe2(ends, O_CLOEXEC)) {
            error = errno;
            break;
        }
        /* The child reads from the first pipe and writes to the others. */
        ours[i] = ends[i == 0 ? 1 : 0];
        child[count] = park(ends[i == 0 ? 0 : 1]);
        error = child[count] < 0 ? errno : 0;
        close(ends[i == 0 ? 0 : 1]);
        count++;
    }
    for (int i = 0; i < extra && !error; i++) {
        child[count] = park(given[i]);
        error = child[count] < 0 ? errno : 0;
        count++;
    }
    if (!error) {
        char **argv = copy_strings(env, arguments);

        error = argv && argv[0] ? start(argv, child, count, &pid) : ENOMEM;
        free_strings(argv);
    }
    close_all(child, count);
    if (error) {
        close_all(ours, 3);
        return -error;
    }
    (*env)->SetIntArrayRegion(env, pipes, 0, 3, (const jint *)ours);
    return pid;
}

/*
 * Waits until the process is over, but leaves its number reserved, so that kill() cannot
 * hit a stranger that got the same number.
 */
JNIEXPORT void JNICALL
Java_org_ccncemu_android_vm_NativeProcess_await(JNIEnv *env, jclass class, jint pid)
{
    siginfo_t info;

    (void)env;
    (void)class;
    while (waitid(P_PID, (id_t)pid, &info, WEXITED | WNOWAIT) < 0 && errno == EINTR) {
    }
}

/* Releases the number; returns the exit code or minus the signal that ended the process. */
JNIEXPORT jint JNICALL
Java_org_ccncemu_android_vm_NativeProcess_reap(JNIEnv *env, jclass class, jint pid)
{
    int status;

    (void)env;
    (void)class;
    while (waitpid(pid, &status, 0) < 0) {
        if (errno != EINTR) {
            return -errno;
        }
    }
    return WIFSIGNALED(status) ? -WTERMSIG(status) : WEXITSTATUS(status);
}

JNIEXPORT void JNICALL
Java_org_ccncemu_android_vm_NativeProcess_kill(JNIEnv *env, jclass class, jint pid)
{
    (void)env;
    (void)class;
    kill(pid, SIGKILL);
}
