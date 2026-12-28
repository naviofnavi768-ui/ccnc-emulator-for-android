/* Runs /ccos/mock/service.py under the name by which this file was started. */
#include <libgen.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

int main(int argc, char **argv)
{
    char *name = basename(argv[0]);
    char *arguments[64] = {name, "/ccos/mock/service.py", name};
    int count = 3;

    for (int i = 1; i < argc && count < 63; i++) {
        arguments[count++] = argv[i];
    }
    /* The compatibility libraries are made for C++ programs, which Python is not. */
    const char *preload = getenv("LD_PRELOAD");
    if (preload && strstr(preload, "libapp-launch-qemu.so")) {
        char list[1024];
        snprintf(list, sizeof(list), "libstdc++.so.6:%s", preload);
        setenv("LD_PRELOAD", list, 1);
    }
    setenv("PYTHONHOME", "/usr", 1);
    execv("/usr/bin/python3", arguments);
    perror("python3");
    return 127;
}
