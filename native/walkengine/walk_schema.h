#ifndef WALK_SCHEMA_H
#define WALK_SCHEMA_H

typedef struct Field Field;
typedef struct Rec Rec;
typedef struct Schema Schema;

struct Field {
    char *name;
    char *type;
    char *unit;
    Field *kids;
    int nkids;
};

struct Rec {
    char *name;
    int code;
    Field *fields;
    int nfields;
    /* 1: every field is stored, and an unknown number is the sentinel. 0: an omitted field is unknown. */
    int fixed;
};

struct Schema {
    char *text;
    int text_len;
    Rec *recs;
    int nrecs;
};

void schema_free(Schema *s);
int schema_parse(const char *text, int len, Schema **out);
const Rec *schema_find(const Schema *s, const char *name);
const Rec *schema_code(const Schema *s, int code);

#endif
