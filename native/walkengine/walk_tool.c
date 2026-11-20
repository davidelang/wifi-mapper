#define _FILE_OFFSET_BITS 64
#include "walk_engine.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int dump_path(const char *path, int resync) {
    FILE *fp;
    long n;
    uint8_t *buf;
    char *text = NULL;
    int text_n = 0;
    int rc;
    fp = fopen(path, "rb");
    if (fp == NULL) {
        fprintf(stderr, "open %s failed\n", path);
        return 1;
    }
    if (fseek(fp, 0, SEEK_END) != 0) {
        fclose(fp);
        return 1;
    }
    n = ftell(fp);
    if (n < 0) {
        fclose(fp);
        return 1;
    }
    rewind(fp);
    buf = (uint8_t *)malloc((size_t)n + 1);
    if (buf == NULL) {
        fclose(fp);
        return 1;
    }
    if (fread(buf, 1, (size_t)n, fp) != (size_t)n) {
        free(buf);
        fclose(fp);
        return 1;
    }
    fclose(fp);
    rc = walk_dump(buf, (size_t)n, resync, &text, &text_n);
    free(buf);
    if (rc != WALK_OK) {
        free(text);
        fprintf(stderr, "dump %s failed\n", path);
        return 1;
    }
    if (text_n > 0) {
        fwrite(text, 1, (size_t)text_n, stdout);
        if (text[text_n - 1] != '\n') fputc('\n', stdout);
    }
    free(text);
    return 0;
}

int main(int argc, char **argv) {
    int resync = 0;
    int i = 1;
    int rc = 0;
    if (argc < 2) {
        fprintf(stderr, "usage: walk_dump [--resync] file...\n");
        return 2;
    }
    if (strcmp(argv[1], "--resync") == 0) {
        resync = 1;
        i++;
    }
    if (i >= argc) {
        fprintf(stderr, "usage: walk_dump [--resync] file...\n");
        return 2;
    }
    for (; i < argc; i++) {
        if (dump_path(argv[i], resync) != 0) rc = 1;
    }
    return rc;
}
