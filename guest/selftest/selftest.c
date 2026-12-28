/*
 * Self-test of the virtual machine, run without any vehicle firmware.
 *
 * Draws a test card on the framebuffer, marks every touch and key, and plays a short
 * tone, so that a user can see that display, input and sound work on their phone
 * before copying a large firmware image to it. Lines starting with CCNC_ go to the
 * serial console, where the app reads them.
 */
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/fb.h>
#include <linux/input.h>
#include <linux/kd.h>
#include <math.h>
#include <poll.h>
#include <sound/asound.h>
#include <stdarg.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#define MAX_DEVICES 16

static uint8_t *pixels;
static unsigned width, height, stride, depth;
static int console = -1;

/* ---- drawing ---------------------------------------------------------------- */

static void put_pixel(unsigned x, unsigned y, uint32_t rgb)
{
    if (x >= width || y >= height) {
        return;
    }
    if (depth == 32) {
        ((uint32_t *)(pixels + (size_t)y * stride))[x] = rgb;
    } else {
        ((uint16_t *)(pixels + (size_t)y * stride))[x] =
            (rgb >> 8 & 0xf800) | (rgb >> 5 & 0x07e0) | (rgb >> 3 & 0x001f);
    }
}

static void fill(int left, int top, int columns, int rows, uint32_t rgb)
{
    for (int y = top; y < top + rows; y++) {
        for (int x = left; x < left + columns; x++) {
            put_pixel(x, y, rgb);
        }
    }
}

/* The kernel console owns the font, so let it write the text. */
__attribute__((format(printf, 3, 4)))
static void text(int row, int column, const char *format, ...)
{
    char line[256];
    va_list arguments;

    va_start(arguments, format);
    vsnprintf(line, sizeof(line), format, arguments);
    va_end(arguments);
    dprintf(console, "\033[%d;%dH%s", row, column, line);
}

static int open_display(void)
{
    struct fb_var_screeninfo mode;
    struct fb_fix_screeninfo layout;
    int fd = open("/dev/fb0", O_RDWR | O_CLOEXEC);

    if (fd < 0 || ioctl(fd, FBIOGET_VSCREENINFO, &mode) || ioctl(fd, FBIOGET_FSCREENINFO, &layout)) {
        printf("CCNC_SELFTEST_DISPLAY: failed (%s)\n", strerror(errno));
        return -1;
    }
    width = mode.xres;
    height = mode.yres;
    stride = layout.line_length;
    depth = mode.bits_per_pixel;
    pixels = mmap(NULL, (size_t)stride * height, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0);
    if (pixels == MAP_FAILED || (depth != 32 && depth != 16)) {
        printf("CCNC_SELFTEST_DISPLAY: failed (%u bits per pixel)\n", depth);
        return -1;
    }
    console = open("/dev/tty1", O_RDWR | O_CLOEXEC);
    ioctl(console, KDSKBMODE, K_OFF);      /* do not echo keys into the picture */
    dprintf(console, "\033[2J\033[?25l"); /* clear, hide the cursor */
    printf("CCNC_SELFTEST_DISPLAY: %ux%u, %u bits per pixel\n", width, height, depth);
    return 0;
}

static void draw_test_card(void)
{
    static const uint32_t bars[] = {
        0xffffff, 0xffff00, 0x00ffff, 0x00ff00, 0xff00ff, 0xff0000, 0x0000ff, 0x000000,
    };
    const int count = sizeof(bars) / sizeof(bars[0]);
    const int band = height / 6;

    for (int i = 0; i < count; i++) {
        fill(width * i / count, height - 2 * band, width / count + 1, band, bars[i]);
    }
    /* Line by line: the display driver finds changes by page faults, one for each line. */
    for (unsigned y = height - band; y < height; y++) {
        for (unsigned x = 0; x < width; x++) {
            uint32_t level = x * 255 / (width - 1);
            put_pixel(x, y, level << 16 | level << 8 | level);
        }
    }
    /* A complete frame proves that no edge of the picture is cut off. */
    fill(0, 0, width, 2, 0x00a0ff);
    fill(0, height - 2, width, 2, 0x00a0ff);
    fill(0, 0, 2, height, 0x00a0ff);
    fill(width - 2, 0, 2, height, 0x00a0ff);
}

/* ---- sound ------------------------------------------------------------------ */

/* HDA codecs start muted. Switch every playback control on, at full level. */
static void unmute(void)
{
    struct snd_ctl_elem_list list = {0};
    int fd = open("/dev/snd/controlC0", O_RDWR | O_CLOEXEC);

    if (fd < 0 || ioctl(fd, SNDRV_CTL_IOCTL_ELEM_LIST, &list) || !list.count) {
        close(fd);
        return;
    }
    list.space = list.count;
    list.pids = calloc(list.count, sizeof(*list.pids));
    ioctl(fd, SNDRV_CTL_IOCTL_ELEM_LIST, &list);
    for (unsigned i = 0; i < list.used; i++) {
        struct snd_ctl_elem_info info = {.id = list.pids[i]};
        struct snd_ctl_elem_value value = {.id = list.pids[i]};

        if (!strstr((char *)list.pids[i].name, "Playback") || ioctl(fd, SNDRV_CTL_IOCTL_ELEM_INFO, &info)) {
            continue;
        }
        for (unsigned channel = 0; channel < info.count && channel < 128; channel++) {
            value.value.integer.value[channel] =
                info.type == SNDRV_CTL_ELEM_TYPE_BOOLEAN ? 1 : info.value.integer.max;
        }
        if (info.type == SNDRV_CTL_ELEM_TYPE_BOOLEAN || info.type == SNDRV_CTL_ELEM_TYPE_INTEGER) {
            ioctl(fd, SNDRV_CTL_IOCTL_ELEM_WRITE, &value);
        }
    }
    free(list.pids);
    close(fd);
}

static void set_mask(struct snd_pcm_hw_params *params, int parameter, unsigned value)
{
    struct snd_mask *mask = &params->masks[parameter - SNDRV_PCM_HW_PARAM_FIRST_MASK];

    memset(mask, 0, sizeof(*mask));
    mask->bits[value / 32] = 1u << value % 32;
}

static void set_interval(struct snd_pcm_hw_params *params, int parameter, unsigned value)
{
    struct snd_interval *interval = &params->intervals[parameter - SNDRV_PCM_HW_PARAM_FIRST_INTERVAL];

    interval->min = interval->max = value;
    interval->openmin = interval->openmax = 0;
    interval->integer = 1;
}

static void play_tone(void)
{
    enum { RATE = 48000, PERIOD = 1024, PERIODS = 8 };
    struct snd_pcm_hw_params hardware;
    struct snd_pcm_sw_params software = {0};
    static int16_t samples[RATE / 2 / PERIOD * PERIOD][2];
    const int frames = sizeof(samples) / sizeof(samples[0]);
    int fd = open("/dev/snd/pcmC0D0p", O_RDWR | O_CLOEXEC);

    if (fd < 0) {
        printf("CCNC_SELFTEST_SOUND: no sound device\n");
        return;
    }
    memset(&hardware, 0, sizeof(hardware));
    for (unsigned i = 0; i < sizeof(hardware.masks) / sizeof(hardware.masks[0]); i++) {
        memset(&hardware.masks[i], 0xff, sizeof(hardware.masks[i]));
    }
    for (unsigned i = 0; i < sizeof(hardware.intervals) / sizeof(hardware.intervals[0]); i++) {
        hardware.intervals[i].max = UINT32_MAX;
    }
    hardware.rmask = UINT32_MAX;
    set_mask(&hardware, SNDRV_PCM_HW_PARAM_ACCESS, SNDRV_PCM_ACCESS_RW_INTERLEAVED);
    set_mask(&hardware, SNDRV_PCM_HW_PARAM_FORMAT, SNDRV_PCM_FORMAT_S16_LE);
    set_interval(&hardware, SNDRV_PCM_HW_PARAM_CHANNELS, 2);
    set_interval(&hardware, SNDRV_PCM_HW_PARAM_RATE, RATE);
    set_interval(&hardware, SNDRV_PCM_HW_PARAM_PERIOD_SIZE, PERIOD);
    set_interval(&hardware, SNDRV_PCM_HW_PARAM_PERIODS, PERIODS);
    software.period_step = 1;
    software.avail_min = PERIOD;
    software.start_threshold = PERIOD * 2;
    software.stop_threshold = PERIOD * PERIODS;
    software.boundary = PERIOD * PERIODS;
    while (software.boundary * 2 <= (unsigned long)INT32_MAX - PERIOD * PERIODS) {
        software.boundary *= 2;
    }
    for (int i = 0; i < frames; i++) {
        double fade = fmin(1, fmin(i, frames - i) / 2000.0);
        double pitch = i < frames / 2 ? 660 : 880;
        samples[i][0] = samples[i][1] = (int16_t)(fade * 6000 * sin(2 * M_PI * pitch * i / RATE));
    }
    unmute();
    if (ioctl(fd, SNDRV_PCM_IOCTL_HW_PARAMS, &hardware) || ioctl(fd, SNDRV_PCM_IOCTL_SW_PARAMS, &software) ||
        ioctl(fd, SNDRV_PCM_IOCTL_PREPARE)) {
        printf("CCNC_SELFTEST_SOUND: cannot set up playback (%s)\n", strerror(errno));
        close(fd);
        return;
    }
    for (int offset = 0; offset < frames;) {
        struct snd_xferi transfer = {.buf = samples[offset], .frames = PERIOD};

        if (ioctl(fd, SNDRV_PCM_IOCTL_WRITEI_FRAMES, &transfer)) {
            if (errno == EPIPE && !ioctl(fd, SNDRV_PCM_IOCTL_PREPARE)) {
                continue;
            }
            printf("CCNC_SELFTEST_SOUND: playback failed (%s)\n", strerror(errno));
            close(fd);
            return;
        }
        offset += transfer.result;
    }
    ioctl(fd, SNDRV_PCM_IOCTL_DRAIN);
    close(fd);
    printf("CCNC_SELFTEST_SOUND: played\n");
}

/* ---- input ------------------------------------------------------------------ */

static struct pollfd devices[MAX_DEVICES];
static int device_count;

static void open_inputs(void)
{
    /* USB devices are found some time after the kernel has started. */
    for (int attempt = 0; attempt < 50 && device_count < 2; attempt++) {
        DIR *directory = opendir("/dev/input");
        struct dirent *entry;

        while (directory && (entry = readdir(directory))) {
            static char known[MAX_DEVICES][32];
            char path[300], name[128] = "";
            int seen = 0, fd;

            for (int i = 0; i < device_count; i++) {
                seen |= !strcmp(known[i], entry->d_name);
            }
            if (seen || strncmp(entry->d_name, "event", 5) || device_count == MAX_DEVICES) {
                continue;
            }
            snprintf(path, sizeof(path), "/dev/input/%s", entry->d_name);
            fd = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
            if (fd < 0) {
                continue;
            }
            ioctl(fd, EVIOCGNAME(sizeof(name)), name);
            if (!strstr(name, "USB")) { /* the power button is not interesting */
                close(fd);
                continue;
            }
            printf("CCNC_SELFTEST_INPUT: %s\n", name);
            snprintf(known[device_count], sizeof(known[0]), "%.31s", entry->d_name);
            devices[device_count].fd = fd;
            devices[device_count++].events = POLLIN;
        }
        if (directory) {
            closedir(directory);
        }
        usleep(100000);
    }
}

static void read_inputs(int fd)
{
    static int raw_x, raw_y, down, was_down;
    struct input_event events[64];
    ssize_t size = read(fd, events, sizeof(events));

    for (ssize_t i = 0; i < size / (ssize_t)sizeof(events[0]); i++) {
        const struct input_event *event = &events[i];

        if (event->type == EV_ABS && event->code == ABS_X) {
            raw_x = event->value;
        } else if (event->type == EV_ABS && event->code == ABS_Y) {
            raw_y = event->value;
        } else if (event->type == EV_KEY && event->code == BTN_LEFT) {
            down = event->value;
        } else if (event->type == EV_KEY && event->value == 1) {
            printf("CCNC_SELFTEST_KEY: %d\n", event->code);
            text(10, 5, "key    code %3d       ", event->code);
            if (event->code == KEY_F8) {
                play_tone();
            }
        } else if (event->type == EV_SYN) {
            /* The button arrives before the position it belongs to. */
            int x = (int)((int64_t)raw_x * width / 32768), y = (int)((int64_t)raw_y * height / 32768);

            if (down) {
                fill(x - 6, y - 6, 12, 12, 0xff8000);
            }
            if (down != was_down) {
                printf("CCNC_SELFTEST_TOUCH: %s %d %d\n", down ? "down" : "up", x, y);
                text(9, 5, "touch  x %4d  y %4d  %s  ", x, y, down ? "down" : "up  ");
                was_down = down;
            }
        }
    }
    fflush(stdout);
}

int main(void)
{
    struct timespec started, now;
    unsigned frame = 0;

    setvbuf(stdout, NULL, _IOLBF, 0);
    clock_gettime(CLOCK_MONOTONIC, &started); /* counts from the start of the kernel */
    if (open_display()) {
        return 1;
    }
    text(2, 5, "\033[1mccNC emulator self-test\033[0m");
    text(4, 5, "The frame, the colour bars and the grey scale should be complete.");
    text(5, 5, "Touch the picture: an orange trail should follow your finger.");
    text(6, 5, "F8 plays the test tone again.");
    text(8, 5, "%ld processors, kernel ready after %ld.%01ld s of guest time", sysconf(_SC_NPROCESSORS_ONLN),
         (long)started.tv_sec, started.tv_nsec / 100000000);
    draw_test_card();
    open_inputs();
    printf("CCNC_SELFTEST_READY\n");
    play_tone();
    for (;;) {
        /* A moving block makes a frozen picture obvious. */
        const int track = height * 7 / 12, size = height / 18;
        int position = frame * 24 % (width - size - 8) + 4;

        fill(4, track, width - 8, size, 0x101010);
        fill(position, track, size, size, 0x00a0ff);
        if (++frame % 32 == 0) {
            clock_gettime(CLOCK_MONOTONIC, &now);
            text(11, 5, "frames %u  guest clock %ld s  ", frame, (long)now.tv_sec);
        }
        if (poll(devices, device_count, 50) > 0) {
            for (int i = 0; i < device_count; i++) {
                if (devices[i].revents & POLLIN) {
                    read_inputs(devices[i].fd);
                }
            }
        }
    }
}
