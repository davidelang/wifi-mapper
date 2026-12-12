#include "walk_schema.h"

#include <ctype.h>
#include <stdlib.h>
#include <string.h>

static char *dup_n(const char *s, int n) {
    char *out = (char *)malloc((size_t)n + 1);
    if (out == NULL) return NULL;
    memcpy(out, s, (size_t)n);
    out[n] = 0;
    return out;
}

static char *dup_str(const char *s) {
    return dup_n(s, (int)strlen(s));
}

static void field_free(Field *f) {
    int i;
    if (f == NULL) return;
    free(f->name);
    free(f->type);
    free(f->unit);
    for (i = 0; i < f->nkids; i++) field_free(&f->kids[i]);
    free(f->kids);
}

void schema_free(Schema *s) {
    int i, k;
    if (s == NULL) return;
    free(s->text);
    for (i = 0; i < s->nrecs; i++) {
        free(s->recs[i].name);
        for (k = 0; k < s->recs[i].nfields; k++) field_free(&s->recs[i].fields[k]);
        free(s->recs[i].fields);
    }
    free(s->recs);
    free(s);
}

typedef struct Tokens {
    char **t;
    int n;
} Tokens;

static void tokens_free(Tokens *t) {
    int i;
    for (i = 0; i < t->n; i++) free(t->t[i]);
    free(t->t);
    t->t = NULL;
    t->n = 0;
}

static int tokens_add(Tokens *t, const char *s, int n) {
    char **next;
    char *copy;
    if (n <= 0) return 0;
    copy = dup_n(s, n);
    if (copy == NULL) return -1;
    next = (char **)realloc(t->t, (size_t)(t->n + 1) * sizeof(char *));
    if (next == NULL) {
        free(copy);
        return -1;
    }
    t->t = next;
    t->t[t->n++] = copy;
    return 0;
}

static int tokenize(const char *line, Tokens *out) {
    int depth = 0;
    const char *start = NULL;
    const char *p;
    memset(out, 0, sizeof(*out));
    for (p = line; *p; p++) {
        if (*p == '(') {
            if (start == NULL) start = p;
            depth++;
        } else if (*p == ')') {
            if (start == NULL) start = p;
            if (depth > 0) depth--;
        } else if (isspace((unsigned char)*p) && depth == 0) {
            if (start != NULL) {
                if (tokens_add(out, start, (int)(p - start)) != 0) return -1;
                start = NULL;
            }
        } else if (start == NULL) {
            start = p;
        }
    }
    if (start != NULL && tokens_add(out, start, (int)(p - start)) != 0) return -1;
    return 0;
}

static char *unwrap(const char *token) {
    int n = (int)strlen(token);
    int a = 0;
    if (n > 0 && token[0] == '(') a = 1;
    if (n > a && token[n - 1] == ')') n--;
    return dup_n(token + a, n - a);
}

static int parse_fields(char **tok, int ntok, int *io, Field **out, int *nout);

static int add_field(Field **out, int *nout, Field field) {
    Field *next = (Field *)realloc(*out, (size_t)(*nout + 1) * sizeof(Field));
    if (next == NULL) return -1;
    *out = next;
    (*out)[*nout] = field;
    (*nout)++;
    return 0;
}

static int parse_fields(char **tok, int ntok, int *io, Field **out, int *nout) {
    int i = *io;
    *out = NULL;
    *nout = 0;
    while (i < ntok) {
        Field field;
        const char *name;
        const char *kind;
        memset(&field, 0, sizeof(field));
        name = tok[i];
        if (name[0] == ')') break;
        if (i + 1 >= ntok) return -1;
        kind = tok[i + 1];
        field.name = dup_str(name);
        if (field.name == NULL) return -1;
        if (strcmp(kind, "list") == 0) {
            const char *elem;
            if (i + 3 >= ntok) return -1;
            elem = tok[i + 2];
            field.type = dup_str("list");
            if (strcmp(elem, "object") == 0) {
                char *body = unwrap(tok[i + 3]);
                Tokens inner;
                Field *kids = NULL;
                int nkids = 0;
                int at = 0;
                if (body == NULL) return -1;
                if (tokenize(body, &inner) != 0) {
                    free(body);
                    return -1;
                }
                free(body);
                if (parse_fields(inner.t, inner.n, &at, &kids, &nkids) != 0) {
                    tokens_free(&inner);
                    return -1;
                }
                tokens_free(&inner);
                field.unit = dup_str("object");
                field.kids = kids;
                field.nkids = nkids;
                i += 4;
            } else {
                Field *item = (Field *)calloc(1, sizeof(Field));
                if (item == NULL) return -1;
                item->name = dup_str("item");
                item->type = dup_str(elem);
                item->unit = dup_str(tok[i + 3]);
                field.unit = dup_str(tok[i + 3]);
                field.kids = item;
                field.nkids = 1;
                i += 4;
            }
        } else if (strcmp(kind, "object") == 0) {
            char *body;
            Tokens inner;
            Field *kids = NULL;
            int nkids = 0;
            int at = 0;
            if (i + 2 >= ntok) return -1;
            body = unwrap(tok[i + 2]);
            if (body == NULL) return -1;
            if (tokenize(body, &inner) != 0) {
                free(body);
                return -1;
            }
            free(body);
            if (parse_fields(inner.t, inner.n, &at, &kids, &nkids) != 0) {
                tokens_free(&inner);
                return -1;
            }
            tokens_free(&inner);
            field.type = dup_str("object");
            field.unit = dup_str("object");
            field.kids = kids;
            field.nkids = nkids;
            i += 3;
        } else {
            if (i + 2 >= ntok) return -1;
            field.type = dup_str(kind);
            field.unit = dup_str(tok[i + 2]);
            i += 3;
        }
        if (field.type == NULL || field.unit == NULL) return -1;
        if (add_field(out, nout, field) != 0) return -1;
    }
    *io = i;
    return 0;
}

static int known_preamble(const char *key) {
    static const char *keys[] = {
        "endian", "byte_order", "length_counts", "frame", "checksum", "end_offset", "end_slots",
        "presence", "compact", "bytes", "list", "unknown_record", "bssid", "ssid", "rssi",
        "channel", "band", "width", "escape", "capabilities", "ies", "rtt", "bssid_tail",
        "page_size", "page_used_offset", "page_used_type", "pages_begin", "bytes_len", "list_count",
        "reserved_slot", "range_blank", "rest", "segment_block",
        NULL
    };
    int i;
    for (i = 0; keys[i] != NULL; i++) {
        if (strcmp(key, keys[i]) == 0) return 1;
    }
    return 0;
}

int schema_parse(const char *text, int len, Schema **out) {
    Schema *s;
    int i = 0;
    int ended = 0;
    if (len < 7 || strncmp(text, "WALK 2\n", 7) != 0) return -1;
    s = (Schema *)calloc(1, sizeof(Schema));
    if (s == NULL) return -1;
    s->text = dup_n(text, len);
    s->text_len = len;
    if (s->text == NULL) {
        schema_free(s);
        return -1;
    }
    while (i < len) {
        int line_end = i;
        char *line;
        Tokens tok;
        while (line_end < len && text[line_end] != '\n') line_end++;
        line = dup_n(text + i, line_end - i);
        i = line_end < len ? line_end + 1 : line_end;
        if (line == NULL) {
            schema_free(s);
            return -1;
        }
        if (line[0] == 0 || strncmp(line, "WALK ", 5) == 0) {
            free(line);
            continue;
        }
        if (strcmp(line, "END-HEADER") == 0) {
            ended = 1;
            free(line);
            break;
        }
        if (tokenize(line, &tok) != 0) {
            free(line);
            schema_free(s);
            return -1;
        }
        free(line);
        if (tok.n == 0) {
            tokens_free(&tok);
            continue;
        }
        if (strcmp(tok.t[0], "record") == 0) {
            Rec rec;
            int at = 3;
            Field *fields = NULL;
            int nfields = 0;
            memset(&rec, 0, sizeof(rec));
            if (tok.n < 3) {
                tokens_free(&tok);
                schema_free(s);
                return -1;
            }
            rec.name = dup_str(tok.t[1]);
            rec.code = atoi(tok.t[2]);
            if (at < tok.n && (strcmp(tok.t[at], "fixed") == 0 || strcmp(tok.t[at], "omit") == 0)) {
                rec.fixed = strcmp(tok.t[at], "fixed") == 0;
                at++;
            }
            if (parse_fields(tok.t, tok.n, &at, &fields, &nfields) != 0) {
                tokens_free(&tok);
                schema_free(s);
                return -1;
            }
            rec.fields = fields;
            rec.nfields = nfields;
            {
                Rec *next = (Rec *)realloc(s->recs, (size_t)(s->nrecs + 1) * sizeof(Rec));
                if (next == NULL || rec.name == NULL) {
                    tokens_free(&tok);
                    schema_free(s);
                    return -1;
                }
                s->recs = next;
                s->recs[s->nrecs++] = rec;
            }
        } else if (!known_preamble(tok.t[0])) {
            tokens_free(&tok);
            schema_free(s);
            return -1;
        }
        tokens_free(&tok);
    }
    if (!ended || s->nrecs == 0) {
        schema_free(s);
        return -1;
    }
    *out = s;
    return 0;
}

const Rec *schema_find(const Schema *s, const char *name) {
    int i;
    for (i = 0; i < s->nrecs; i++) {
        if (strcmp(s->recs[i].name, name) == 0) return &s->recs[i];
    }
    return NULL;
}

const Rec *schema_code(const Schema *s, int code) {
    int i;
    for (i = 0; i < s->nrecs; i++) {
        if (s->recs[i].code == code) return &s->recs[i];
    }
    return NULL;
}
