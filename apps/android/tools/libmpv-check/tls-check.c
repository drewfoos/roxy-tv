/*
 * Opens an address with FFmpeg's own I/O, as mpv's stream does, and reads from it: the check of
 * ffmpeg/0003 (tls-check.py, run.sh tls). Built against a desktop build of the AAR's FFmpeg
 * with mbedtls, whose list of the system's certificate folders run.sh points at the check's.
 *
 *   tls-check <url> <tls_verify 0|1>
 * Prints "read N bytes" and exits 0, or "refused: <FFmpeg's error>" and exits 1.
 */
#include <stdio.h>
#include <stdlib.h>

#include <libavformat/avformat.h>
#include <libavformat/avio.h>
#include <libavutil/dict.h>
#include <libavutil/error.h>

int main(int argc, char **argv)
{
    if (argc != 3)
        return 2;
    avformat_network_init();
    AVDictionary *opts = NULL;
    av_dict_set(&opts, "tls_verify", argv[2], 0);
    AVIOContext *pb = NULL;
    int ret = avio_open2(&pb, argv[1], AVIO_FLAG_READ, NULL, &opts);
    av_dict_free(&opts);
    if (ret < 0) {
        printf("refused: %s\n", av_err2str(ret));
        return 1;
    }
    unsigned char buf[4096];
    long total = 0;
    while ((ret = avio_read(pb, buf, sizeof(buf))) > 0)
        total += ret;
    avio_closep(&pb);
    printf("read %ld bytes\n", total);
    return total > 0 ? 0 : 1;
}
