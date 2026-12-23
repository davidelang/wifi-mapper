#include "walk_place.h"
#include "walk_engine.h"
#include "walk_bag.h"

#include <array>
#include <climits>
#include <functional>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <map>
#include <mutex>
#include <optional>
#include <set>
#include <string>
#include <unistd.h>
#include <unordered_map>
#include <utility>
#include <vector>

using std::string;
using std::vector;

static const double PI = 3.14159265358979323846;
static const double STILL_M = 0.25;
static const double COMPASS_Q = 2.0;
static const double EARTH_R = 6378137.0;
static const int64_t SOURCE_MAX_AGE_NS = 2000000000LL;
static const char *REDACTED = "02:00:00:00:00:00";
static const char *GRADE_UNPLACED = "unplaced";
static const char *GRADE_WEAK = "weak";
static const char *GRADE_STRONG = "strong";
static const char *GRADE_SOLID = "solid";
static const char *INTO_WALK = "walk";
static const char *INTO_VENUE = "venue";
static const char *REJECT_FAR = "far_from_walk";
static const char *REJECT_FLOOR = "unknown_floor";
static const char *REJECT_ZERO = "zero";
static const char *REJECT_RESIDUAL = "residual";

struct D {
    bool ok = false;
    double v = 0;
    static D no() { return {false, 0}; }
    static D yes(double x) { return {true, x}; }
};

static bool is_finite(double x) { return std::isfinite(x); }
static double clampd(double x, double lo, double hi) { return std::max(lo, std::min(hi, x)); }

struct Ref {
    string run, level, frame;
    bool operator<(const Ref &o) const {
        if (run != o.run) return run < o.run;
        if (level != o.level) return level < o.level;
        return frame < o.frame;
    }
    bool operator==(const Ref &o) const { return run == o.run && level == o.level && frame == o.frame; }
};

struct Reject {
    int seq;
    double residual;
    std::optional<string> reason;
    bool operator==(const Reject &o) const { return seq == o.seq && reason == o.reason && std::fabs(residual - o.residual) < 1e-12; }
};

struct Node {
    std::optional<string> bssid, address;
    double x, y, offset;
};

struct Place {
    int version = 0;
    string frame, grade;
    double tx = 0, ty = 0, scale = 1;
    vector<int> seqs;
    D yaw, residual, rejected_scale, field_ut, heading_spread;
    std::optional<int> fix_count;
    std::optional<int64_t> span_ms;
    D spread, accuracy, vertical;
    std::optional<bool> compass_rejected;
    std::optional<string> reject_reason, near, into, geometry, stop_source;
    vector<Reject> rejected;
    vector<Node> nodes;
    D rssi_offset, heading_drift, stop_n_eff, stop_rho;
    std::optional<bool> bridge;
    std::optional<int> moving_count;
};

struct Rtt {
    bool ok = false;
    string status;
    D dist, stddev;
    std::optional<int> attempts, successes;
};

struct Obs {
    string bssid, ssid;
    bool has_ssid = false;
    int rssi = 0;
    int freq = 0;
    int64_t heard = 0;
    bool out_of_plan = false;
    D beacon_x, beacon_y;
    bool has_beacon_reason = false;
    string beacon_reason;
    Rtt rtt;
};

struct Uwb {
    bool ok = false;
    string address;
    D dist, az, el, heading;
};

struct Steps {
    bool ok = false;
    int64_t raw = 0;
    D heading;
    double x = 0, y = 0;
};

struct Ar {
    bool ok = false;
    string tracking;
    int generation = 0;
    double tx = 0, ty = 0, tz = 0;
};

struct Gps {
    bool ok = false;
    double lat = 0, lon = 0;
    D acc, alt, vert;
    bool has_time = false;
    int64_t time_ms = 0;
    bool has_elapsed = false;
    int64_t elapsed = 0;
    string source;
};

struct NorthAlignment {
    bool ok = false;
    int generation = 0;
    D heading, accuracy, field, spread;
};

struct Line {
    int seq = 0;
    string type, device, run, level, source_run;
    int64_t utc = 0, mono = 0;
    bool has_loc = false;
    Gps gps;
    Ar ar;
    Steps steps;
    vector<Uwb> uwb;
    Uwb uwb_result;
    D heading, step_drift, east, north;
    string good_source;
    vector<Obs> bssids;
    Rtt rtt;
    string rtt_bssid;
    bool has_rtt_bssid = false;
    string mark_label, mark_bssid, mark_source, nfc_uid;
    bool has_mark_label = false, has_mark_bssid = false, has_mark_source = false, has_nfc_uid = false;
    bool unplaced = false;
    NorthAlignment north_align;
    D declination;
    D compass_heading;
    D compass_uncertainty;
};

struct Radio {
    string bssid;
    vector<string> members;
    double x = 0, y = 0, radius = 0;
    bool estimate = false, placed = true;
};

struct VenueGps {
    double lat = 0, lon = 0, acc = 1, x = 0, y = 0;
};

struct AnchorPoint {
    string id, name, nfc, qr;
    double x = 0, y = 0, radius = 0.5;
    bool estimate = false, placed = true, other_floor = false;
};

struct Venue {
    vector<Radio> radios;
    vector<VenueGps> gps;
    vector<AnchorPoint> anchors;
};

struct Settings {
    double gps_anchor = 25, step_drift = 10, move_notice = 2;
    double ar_min = 0.5, ar_max = 1.5, gps_pair = 2, disagree = 45;
    double outlier = 3, unknown_z = 1.5, venue_max = 30, rtt_std = 2, rtt_max = 40;
    int rtt_min_succ = 1;
    double fit_strong = 1.5, fit_weak = 4, res_solid = 1, res_strong = 2, res_weak = 4;
    double uwb_err = 0.5, uwb_off = 30, uwb_angle = 0.25;
    int uwb_min = 3;
    double uwb_module_offset = 0, uwb_module_offset_sigma = 0;
    double uwb_phone_offset = 0, uwb_phone_offset_sigma = 0;
    double rtt_offset = 0, rtt_offset_sigma = 0;
    double phone_height = 1.2, phone_height_sigma = 0.3;
    double tri_degen_err = 15, uwb_angle_sigma_deg = 15;
    double rtt_noise_floor = 0.3, uwb_phone_noise_floor = 0.1, uwb_module_noise_floor = 0.1;
    double tri_drift_slope_sigma = 3.0;
    int tri_3d_min_ranges = 4;
    double tri_3d_min_z_spread = 1.0, tri_mirror_motion_max = 20;
    int rssi_aps = 4, rssi_dbm = -82;
    double rssi_agree = 8, field_min = 20, field_max = 70, gps_rms = 1.5;
    bool stop_est = true;
    double tau = 30;
    int min_fixes = 10;
};

struct StopStats {
    int fix_count = 0;
    int64_t span_ms = 0;
    double spread = 0, accuracy = 0, n_eff = 1, rho = 0;
    string source = "estimated";
};

struct Constraint {
    int seq = 0;
    vector<int> seqs;
    double lx = 0, ly = 0, wx = 0, wy = 0, acc = 1;
    std::optional<StopStats> stop;
    bool into_venue = false, gps = false, still = false;
    int64_t utc = 0;
    D vertical;
};

struct FixObs {
    int seq = 0;
    int64_t utc = 0, mono = 0;
    double lx = 0, ly = 0, east = 0, north = 0, acc = 1;
    bool diff = false;
    bool has_time = false;
    int64_t time_ms = 0;
    vector<int> seqs;
    int line_count = 1;
    int64_t span_ms = 0;
    D vert, alt;
};

struct Placed {
    double x = 0, y = 0;
    string key;
};

struct Reading {
    double yaw = 0, quality = 0;
    vector<int> seqs;
};

struct Choice {
    D yaw;
    bool rejected = false, undecided = false, chosen = false;
    std::optional<string> reason;
};

static std::mutex g_mu;
static std::unordered_map<void *, string> g_walk_path;
static std::unordered_map<string, vector<Line>> g_lines;
static std::unordered_map<string, size_t> g_live_at;
static std::unordered_map<string, int> g_open;

static const Val *getm(const Val *m, const char *k) { return m == NULL ? NULL : val_map_get(m, k); }

static bool is_num(const Val *v) {
    return v != NULL && (v->tag == BAG_I32 || v->tag == BAG_I64 || v->tag == BAG_F64);
}

static double as_f(const Val *v, bool *ok) {
    if (!is_num(v)) {
        if (ok) *ok = false;
        return 0;
    }
    if (ok) *ok = true;
    if (v->tag == BAG_F64) return v->d;
    return (double)v->i;
}

static D getd(const Val *m, const char *k) {
    bool ok = false;
    double v = as_f(getm(m, k), &ok);
    return ok ? D::yes(v) : D::no();
}

static int64_t geti(const Val *m, const char *k, bool *ok) {
    const Val *v = getm(m, k);
    if (!is_num(v)) {
        if (ok) *ok = false;
        return 0;
    }
    if (ok) *ok = true;
    if (v->tag == BAG_F64) return (int64_t)v->d;
    return v->i;
}

static string gets(const Val *m, const char *k, bool *ok) {
    const Val *v = getm(m, k);
    if (v == NULL || v->tag != BAG_STR || v->s == NULL) {
        if (ok) *ok = false;
        return "";
    }
    if (ok) *ok = true;
    return v->s;
}

static bool getb(const Val *m, const char *k) {
    const Val *v = getm(m, k);
    return v != NULL && v->tag == BAG_BOOL && v->i != 0;
}

static string lower_trim(string s) {
    size_t a = 0;
    while (a < s.size() && (s[a] == ' ' || s[a] == '\t')) a++;
    size_t b = s.size();
    while (b > a && (s[b - 1] == ' ' || s[b - 1] == '\t')) b--;
    string o = s.substr(a, b - a);
    for (char &c : o) {
        if (c >= 'A' && c <= 'Z') c = (char)(c - 'A' + 'a');
    }
    return o;
}

static std::optional<string> real_mac(const string &raw) {
    string key = lower_trim(raw);
    if (key.empty() || key == REDACTED) return std::nullopt;
    return key;
}

static string source_run(const Line &line) {
    if (!line.source_run.empty()) return line.source_run;
    return line.run;
}

static string rtt_status_of(const Val *m) {
    const Val *v = m == NULL ? NULL : getm(m, "status");
    if (v == NULL) return "";
    bool ok = false;
    if (v->tag == BAG_STR) return gets(m, "status", &ok);
    if (is_num(v)) {
        int code = (int)as_f(v, &ok);
        if (!ok) return "";
        if (code == 1) return "1";
        if (code == 2) return "2";
        return std::to_string(code);
    }
    return "";
}

static Rtt load_rtt(const Val *m) {
    Rtt r;
    if (m == NULL || m->tag != BAG_MAP) return r;
    r.ok = true;
    r.status = rtt_status_of(m);
    r.dist = getd(m, "distance_m");
    r.stddev = getd(m, "distance_stddev_m");
    bool hk = false;
    int64_t n = geti(m, "attempts", &hk);
    if (hk) r.attempts = (int)n;
    n = geti(m, "successes", &hk);
    if (hk) r.successes = (int)n;
    return r;
}

static Uwb load_uwb(const Val *m) {
    Uwb u;
    if (m == NULL || m->tag != BAG_MAP) return u;
    bool ok = false;
    u.address = gets(m, "address", &ok);
    if (!ok) return u;
    u.ok = true;
    u.dist = getd(m, "distance_m");
    u.az = getd(m, "azimuth_deg");
    u.el = getd(m, "elevation_deg");
    u.heading = getd(m, "heading");
    return u;
}

static Obs load_obs(const Val *m) {
    Obs o;
    bool ok = false;
    o.bssid = gets(m, "bssid", &ok);
    o.ssid = gets(m, "ssid", &ok);
    o.has_ssid = ok && !o.ssid.empty();
    bool hk = false;
    o.rssi = (int)geti(m, "rssi", &hk);
    o.freq = (int)geti(m, "freq_mhz", &hk);
    if (o.freq == 0) {
        bool hb = false;
        bool ho = false;
        int64_t band = geti(m, "band", &hb);
        int64_t off = geti(m, "freq", &ho);
        static const int base[4] = {2400, 4900, 5925, 56000};
        if (hb && ho && band >= 0 && band <= 3 && off >= 0 && off < 65535) o.freq = base[band] + (int)off;
    }
    o.heard = geti(m, "heard_us", &hk);
    o.out_of_plan = getb(m, "out_of_plan");
    o.beacon_x = getd(m, "beacon_x");
    o.beacon_y = getd(m, "beacon_y");
    o.beacon_reason = gets(m, "beacon_position_reason", &ok);
    o.has_beacon_reason = ok;
    const Val *rtt = getm(m, "rtt");
    if (rtt != NULL && rtt->tag == BAG_MAP) o.rtt = load_rtt(rtt);
    return o;
}

static Line line_from_val(const Val *m, const char *type_override) {
    Line line;
    if (m == NULL || m->tag != BAG_MAP) return line;
    bool ok = false;
    bool hk = false;
    line.seq = (int)geti(m, "seq", &hk);
    line.type = type_override != NULL ? type_override : gets(m, "type", &ok);
    if (line.type.empty()) line.type = gets(m, "type", &ok);
    line.device = gets(m, "device", &ok);
    line.run = gets(m, "run", &ok);
    line.level = gets(m, "level", &ok);
    line.source_run = gets(m, "source_run", &ok);
    bool have_utc = false;
    bool have_mono = false;
    line.utc = geti(m, "utc_ms", &have_utc);
    line.mono = geti(m, "mono_us", &have_mono);
    if (!have_utc && !have_mono) {
        int64_t dt = geti(m, "t", &hk);
        if (hk) line.mono = dt * 1000LL;
    }
    if (line.type == "run") {
        int64_t t0 = geti(m, "t0", &hk);
        if (hk) line.utc = t0;
    }
    line.mark_label = gets(m, "mark_label", &ok);
    line.has_mark_label = ok && !line.mark_label.empty();
    line.mark_bssid = gets(m, "mark_bssid", &ok);
    line.has_mark_bssid = ok;
    line.mark_source = gets(m, "mark_source", &ok);
    line.has_mark_source = ok && !line.mark_source.empty();
    line.nfc_uid = gets(m, "nfc_uid", &ok);
    line.has_nfc_uid = ok && !line.nfc_uid.empty();
    line.unplaced = getb(m, "unplaced");
    line.heading = getd(m, "heading");
    line.step_drift = getd(m, "step_drift_m");
    line.east = getd(m, "gps_east_m");
    line.north = getd(m, "gps_north_m");
    line.declination = getd(m, "declination_deg");
    line.good_source = gets(m, "good_source", &ok);
    const Val *gps = getm(m, "gps");
    if (gps != NULL && gps->tag == BAG_MAP && getm(gps, "lat") != NULL && getm(gps, "lon") != NULL) {
        line.gps.ok = true;
        line.gps.lat = as_f(getm(gps, "lat"), &ok);
        line.gps.lon = as_f(getm(gps, "lon"), &ok);
        line.gps.acc = getd(gps, "accuracy_m");
        if (!line.gps.acc.ok) line.gps.acc = getd(gps, "err_horizontal");
        line.gps.alt = getd(gps, "altitude_m");
        if (!line.gps.alt.ok) line.gps.alt = getd(gps, "alt");
        line.gps.vert = getd(gps, "vertical_accuracy_m");
        if (!line.gps.vert.ok) line.gps.vert = getd(gps, "err_up");
        line.gps.time_ms = geti(gps, "time_ms", &line.gps.has_time);
        line.gps.elapsed = geti(gps, "elapsed_realtime_ms", &line.gps.has_elapsed);
        line.gps.source = gets(gps, "source", &ok);
    }
    const Val *ar = getm(m, "arcore");
    if (ar != NULL && ar->tag == BAG_MAP) {
        line.ar.ok = true;
        line.ar.tracking = gets(ar, "tracking", &ok);
        line.ar.generation = (int)geti(ar, "generation", &hk);
        const Val *pose = getm(ar, "pose");
        if (pose != NULL) {
            line.ar.tx = as_f(getm(pose, "tx"), &ok);
            line.ar.ty = as_f(getm(pose, "ty"), &ok);
            line.ar.tz = as_f(getm(pose, "tz"), &ok);
        }
    }
    const Val *st = getm(m, "steps");
    if (st != NULL && st->tag == BAG_MAP &&
        (getm(st, "x") != NULL || getm(st, "y") != NULL || getm(st, "raw") != NULL)) {
        line.steps.ok = true;
        line.steps.raw = geti(st, "raw", &hk);
        line.steps.heading = getd(st, "heading");
        line.steps.x = as_f(getm(st, "x"), &ok);
        line.steps.y = as_f(getm(st, "y"), &ok);
    }
    const Val *uwb = getm(m, "uwb");
    if (uwb != NULL && uwb->tag == BAG_LIST) {
        for (int i = 0; i < uwb->nkids; i++) {
            Uwb u = load_uwb(uwb->kids[i]);
            if (u.ok) line.uwb.push_back(u);
        }
    }
    if (line.type == "uwb") line.uwb_result = load_uwb(m);
    const Val *bs = getm(m, "bssids");
    if (bs != NULL && bs->tag == BAG_LIST) {
        for (int i = 0; i < bs->nkids; i++) {
            if (bs->kids[i] != NULL && bs->kids[i]->tag == BAG_MAP) line.bssids.push_back(load_obs(bs->kids[i]));
        }
    }
    const Val *rtt = getm(m, "rtt");
    if (rtt != NULL && rtt->tag == BAG_MAP) line.rtt = load_rtt(rtt);
    if (line.type == "rtt") {
        line.rtt_bssid = gets(m, "bssid", &ok);
        line.has_rtt_bssid = ok;
    }
    if (line.type == "segment") {
        bool has_id = false;
        int seg = (int)geti(m, "segment_id", &has_id);
        const Val *entries = getm(m, "entries");
        if (has_id && entries != NULL && entries->tag == BAG_LIST && entries->nkids > 1 &&
            entries->kids[1] != NULL && entries->kids[1]->tag == BAG_MAP) {
            const Val *compass = entries->kids[1];
            D heading = getd(compass, "heading");
            if (heading.ok) {
                line.north_align.ok = true;
                line.north_align.generation = seg;
                line.north_align.heading = heading;
                line.north_align.field = getd(compass, "field_ut");
                line.north_align.spread = getd(compass, "heading_spread");
                // The binary decoder stores this error as err. A Kotlin line still names it azimuth_accuracy. 0 is unknown.
                D accuracy = getd(compass, "err");
                if (!accuracy.ok) accuracy = getd(compass, "azimuth_accuracy");
                if (accuracy.ok && accuracy.v == 0) accuracy = D::no();
                line.north_align.accuracy = accuracy;
            }
        }
    }
    if (line.type == "scan" || line.type == "scan_fill") {
        line.compass_heading = getd(m, "compass_heading_rad");
        line.compass_uncertainty = getd(m, "compass_uncertainty_rad");
        // A spread of 0 is a real uncertainty. heading_accuracy_rad of 0 is not this value.
        if (line.compass_uncertainty.ok &&
            (!is_finite(line.compass_uncertainty.v) || line.compass_uncertainty.v < 0)) {
            line.compass_uncertainty = D::no();
        }
        if (!line.ar.ok) {
            const Val *pose = getm(m, "pose");
            if (pose != NULL && pose->tag == BAG_MAP && getm(pose, "tx") != NULL) {
                bool has_id = false;
                int seg = (int)geti(m, "segment_id", &has_id);
                line.ar.ok = true;
                line.ar.tx = as_f(getm(pose, "tx"), &ok);
                line.ar.ty = as_f(getm(pose, "ty"), &ok);
                line.ar.tz = as_f(getm(pose, "tz"), &ok);
                int tracking = (int)geti(pose, "tracking", &hk);
                if (!hk) tracking = 1;
                line.ar.tracking = tracking == 2 ? "PAUSED" : tracking == 3 ? "STOPPED" : "TRACKING";
                line.ar.generation = (int)geti(pose, "generation", &hk);
                if (!hk) line.ar.generation = has_id ? seg : 0;
            }
        }
        if (!line.steps.ok) {
            const Val *st = getm(m, "steps");
            if (st != NULL && st->tag == BAG_MAP &&
                (getm(st, "x") != NULL || getm(st, "y") != NULL || getm(st, "raw") != NULL)) {
                line.steps.ok = true;
                line.steps.raw = geti(st, "raw", &hk);
                line.steps.heading = getd(st, "heading");
                line.steps.x = as_f(getm(st, "x"), &ok);
                line.steps.y = as_f(getm(st, "y"), &ok);
            }
        }
        if (line.good_source.empty()) {
            if (line.ar.ok) line.good_source = "arcore";
            else if (line.steps.ok) line.good_source = "steps";
            else if (line.gps.ok) line.good_source = "gps";
        }
    }
    if (line.type == "position" && !line.ar.ok && getm(m, "tx") != NULL) {
        line.ar.ok = true;
        line.ar.tx = as_f(getm(m, "tx"), &ok);
        line.ar.ty = as_f(getm(m, "ty"), &ok);
        line.ar.tz = as_f(getm(m, "tz"), &ok);
        int tracking = (int)geti(m, "tracking", &hk);
        if (!hk) tracking = 1;
        line.ar.tracking = tracking == 0 ? "STOPPED" : "TRACKING";
        line.ar.generation = (int)geti(m, "segment_id", &hk);
        if (!hk) line.ar.generation = 0;
        if (line.good_source.empty()) line.good_source = "arcore";
    }
    if (line.type == "level") {
        D ola = getd(m, "gps_origin_lat");
        D olo = getd(m, "gps_origin_lon");
        if (ola.ok && olo.ok && is_finite(ola.v) && is_finite(olo.v)) {
            line.east = ola;
            line.north = olo;
        }
    }
    line.has_loc = line.gps.ok || line.ar.ok || line.steps.ok || !line.uwb.empty() ||
        line.heading.ok || line.step_drift.ok || line.east.ok || line.north.ok || !line.good_source.empty();
    if (line.type == "level") line.has_loc = false;
    return line;
}

static std::optional<Placed> place_sample(const Line &line);

static vector<Line> carried(const vector<Line> &lines) {
    bool has_rtt = false;
    bool has_uwb = false;
    for (const Line &line : lines) {
        if (line.type == "rtt") has_rtt = true;
        else if (line.type == "uwb") has_uwb = true;
    }
    if (has_rtt && has_uwb) return lines;
    vector<Line> extra;
    int n = 0;
    for (const Line &line : lines) {
        if (line.type != "scan") continue;
        if (!has_rtt) {
            for (const Obs &obs : line.bssids) {
                if (!obs.rtt.ok) continue;
                n += 1;
                Line copy = line;
                copy.seq = 1000000000 + n;
                copy.type = "rtt";
                copy.bssids.clear();
                copy.rtt = obs.rtt;
                copy.rtt_bssid = obs.bssid;
                copy.has_rtt_bssid = true;
                extra.push_back(copy);
            }
        }
        if (!has_uwb) {
            for (const Uwb &sight : line.uwb) {
                n += 1;
                Line copy = line;
                copy.seq = 1000000000 + n;
                copy.type = "uwb";
                copy.bssids.clear();
                copy.uwb_result = sight;
                copy.uwb.clear();
                extra.push_back(copy);
            }
        }
    }
    if (extra.empty()) return lines;
    vector<Line> out = lines;
    out.insert(out.end(), extra.begin(), extra.end());
    return out;
}

static bool track_type(const string &t) {
    return t == "position" || t == "gps" || t == "gnss" || t == "uwb";
}

static vector<Line> splice_raw(const vector<Line> &lines, const vector<Line> *raw) {
    if (raw == NULL) return lines;
    vector<Line> out;
    for (const Line &line : lines) {
        if (!track_type(line.type)) out.push_back(line);
    }
    out.insert(out.end(), raw->begin(), raw->end());
    return out;
}

static double wrap_pi(double rad) {
    double value = std::fmod(rad, 2.0 * PI);
    if (value > PI) value -= 2.0 * PI;
    if (value <= -PI) value += 2.0 * PI;
    return value;
}

static double ang_diff(double a, double b) { return std::fabs(wrap_pi(a - b)); }

static int grade_rank(const string &grade) {
    if (grade == GRADE_SOLID) return 3;
    if (grade == GRADE_STRONG) return 2;
    if (grade == GRADE_WEAK) return 1;
    return 0;
}

static string lower_grade(const string &grade) {
    if (grade == GRADE_SOLID) return GRADE_STRONG;
    if (grade == GRADE_STRONG) return GRADE_WEAK;
    return grade;
}

static string cap_grade(const string &grade, const string &cap) {
    return grade_rank(grade) > grade_rank(cap) ? cap : grade;
}

static D heading_spread(const vector<double> &headings) {
    if (headings.size() < 2) return D::no();
    double x = 0, y = 0;
    for (double h : headings) {
        x += std::sin(h);
        y += std::cos(h);
    }
    double r = std::hypot(x, y) / (double)headings.size();
    if (r < 1e-9) return D::yes(PI);
    return D::yes(std::sqrt(-2.0 * std::log(std::min(1.0, r))));
}

static std::pair<double, double> undo_drift(double x, double y, D rate) {
    if (!rate.ok || !is_finite(rate.v) || std::fabs(rate.v) < 1e-12) return {x, y};
    double radius = std::hypot(x, y);
    if (radius < 1e-9) return {x, y};
    double arg = std::min(1.0, radius * std::fabs(rate.v) / 2.0);
    double theta = 2.0 * std::asin(arg) * (rate.v < 0 ? -1.0 : 1.0);
    double along = theta / rate.v;
    double chord = std::atan2(x, y);
    double heading = chord - theta / 2.0;
    return {along * std::sin(heading), along * std::cos(heading)};
}

static std::pair<double, double> sim_apply(double tx, double ty, double yaw, double scale, double x, double y) {
    double c = std::cos(yaw), s = std::sin(yaw);
    double rx = c * x - s * y;
    double ry = s * x + c * y;
    return {scale * rx + tx, scale * ry + ty};
}

static std::pair<double, double> apply_place(const Place &p, double x, double y, double yaw) {
    auto u = undo_drift(x, y, p.heading_drift);
    return sim_apply(p.tx, p.ty, yaw, p.scale, u.first, u.second);
}

static std::optional<Placed> place_sample(const Line &line) {
    string key;
    if (line.good_source == "arcore") {
        if (!line.ar.ok || line.ar.tracking != "TRACKING") return std::nullopt;
        key = "ar:" + std::to_string(line.ar.generation);
        return Placed{line.ar.tx, -line.ar.tz, key};
    }
    if (line.good_source == "steps") {
        if (!line.steps.ok) return std::nullopt;
        return Placed{line.steps.x, line.steps.y, "steps"};
    }
    if (line.good_source == "gps") {
        if (!line.east.ok || !line.north.ok) return std::nullopt;
        return Placed{line.east.v, line.north.v, "gps"};
    }
    return std::nullopt;
}

static bool still_pair(const Line &a, const Line &b) {
    bool evidence = false;
    if (a.ar.ok && b.ar.ok) {
        if (std::hypot(a.ar.tx - b.ar.tx, a.ar.tz - b.ar.tz) >= STILL_M) return false;
        evidence = true;
    }
    if (a.steps.ok && b.steps.ok) {
        if (b.steps.raw != a.steps.raw) return false;
        evidence = true;
    }
    return evidence;
}

struct Span {
    int64_t a, b;
    vector<int> seqs;
};

static vector<Span> still_spans(vector<Line> positions) {
    std::sort(positions.begin(), positions.end(), [](const Line &a, const Line &b) { return a.seq < b.seq; });
    vector<Span> spans;
    size_t i = 0;
    while (i < positions.size()) {
        size_t j = i;
        while (j + 1 < positions.size() && still_pair(positions[j], positions[j + 1])) j++;
        if (j > i) {
            Span s;
            s.a = positions[i].mono;
            s.b = positions[j].mono;
            for (size_t k = i; k <= j; k++) s.seqs.push_back(positions[k].seq);
            spans.push_back(s);
        }
        i = j + 1;
    }
    return spans;
}

static bool contains_seq(const vector<int> &xs, int seq) {
    return std::find(xs.begin(), xs.end(), seq) != xs.end();
}

static vector<int> uniq_sorted(vector<int> xs) {
    std::sort(xs.begin(), xs.end());
    xs.erase(std::unique(xs.begin(), xs.end()), xs.end());
    return xs;
}

static bool compass_line_for(const Line &line, const Ref &key, int gen) {
    if (!line.north_align.ok || line.north_align.generation != gen) return false;
    if (line.type != "segment") return false;
    if (!line.run.empty() && source_run(line) != key.run) return false;
    if (!line.level.empty() && line.level != key.level) return false;
    return true;
}

/** The compass offset on this segment: phone-top magnetic heading minus the ARCore phone-top yaw. Declination is not added. */
static D compass_yaw(const vector<Line> &lines, const Ref &key) {
    if (key.frame == "steps" || key.frame == "gps") return D::yes(0);
    if (key.frame.rfind("ar:", 0) != 0) return D::no();
    int gen = 0;
    try {
        gen = std::stoi(key.frame.substr(3));
    } catch (...) {
        return D::no();
    }
    for (const Line &line : lines) {
        if (compass_line_for(line, key, gen) && line.north_align.heading.ok) return line.north_align.heading;
    }
    return D::no();
}

static const Line *north_align_line(const vector<Line> &lines, const Ref &key) {
    if (key.frame.rfind("ar:", 0) != 0) return NULL;
    int gen = 0;
    try {
        gen = std::stoi(key.frame.substr(3));
    } catch (...) {
        return NULL;
    }
    for (const Line &line : lines) {
        if (compass_line_for(line, key, gen)) return &line;
    }
    return NULL;
}

static D north_align_field(const vector<Line> &lines, const Ref &key) {
    const Line *line = north_align_line(lines, key);
    if (line == NULL || !line->north_align.field.ok || !is_finite(line->north_align.field.v)) return D::no();
    return line->north_align.field;
}

static D north_align_spread(const vector<Line> &lines, const Ref &key, D member) {
    const Line *line = north_align_line(lines, key);
    if (line != NULL && line->north_align.spread.ok && is_finite(line->north_align.spread.v)) return line->north_align.spread;
    return member;
}

static D north_align_accuracy(const vector<Line> &lines, const Ref &key) {
    if (key.frame.rfind("ar:", 0) != 0) return D::no();
    int gen = 0;
    try {
        gen = std::stoi(key.frame.substr(3));
    } catch (...) {
        return D::no();
    }
    for (const Line &line : lines) {
        if (compass_line_for(line, key, gen)) return line.north_align.accuracy;
    }
    return D::no();
}

static double compass_quality(D field, D spread, D accuracy, double field_min, double field_max) {
    double quality = COMPASS_Q;
    double low = std::min(field_min, field_max);
    double high = std::max(field_min, field_max);
    if (field.ok && is_finite(field.v) && low > 0 && (field.v < low || field.v > high)) {
        double excess = field.v < low ? low - field.v : field.v - high;
        quality *= low / (low + excess);
    }
    D wobble = spread.ok ? spread : accuracy;
    if (wobble.ok && is_finite(wobble.v) && wobble.v > 0) quality *= 1.0 / (1.0 + wobble.v);
    return quality;
}

static Place base_place(const Ref &key, const string &grade, double tx, double ty, double scale, const vector<int> &seqs, D yaw, D field, D spread, const StopStats *stop) {
    Place p;
    p.frame = key.frame;
    p.grade = grade;
    p.tx = tx;
    p.ty = ty;
    p.scale = scale;
    p.seqs = seqs;
    p.yaw = yaw;
    if (field.ok && is_finite(field.v)) p.field_ut = field;
    p.heading_spread = spread;
    if (stop != NULL) {
        p.fix_count = stop->fix_count;
        p.span_ms = stop->span_ms;
        p.spread = D::yes(stop->spread);
        p.accuracy = D::yes(stop->accuracy);
    }
    p.into = INTO_WALK;
    return p;
}

struct Good {
    double east, north, acc;
};

static std::optional<Good> good_fix(const Line &line, const Settings &s) {
    if (!line.gps.ok || !line.gps.acc.ok) return std::nullopt;
    double acc = line.gps.acc.v;
    if (!is_finite(acc) || acc < 0 || acc > s.gps_anchor) return std::nullopt;
    if (!line.east.ok || !line.north.ok || !is_finite(line.east.v) || !is_finite(line.north.v)) return std::nullopt;
    return Good{line.east.v, line.north.v, acc};
}

struct Svd {
    double u00, u01, u10, u11, s0, s1, v00, v01, v10, v11;
};

static std::pair<double, double> eigen_vector(double p, double q, double r, double lambda) {
    if (std::fabs(q) < 1e-15) return std::fabs(p - lambda) <= std::fabs(r - lambda) ? std::pair<double, double>{1, 0} : std::pair<double, double>{0, 1};
    double x = q, y = lambda - p, n = std::hypot(x, y);
    if (n < 1e-15) return {1, 0};
    return {x / n, y / n};
}

static std::pair<double, double> singular_column(double a, double b, double c, double d, double vx, double vy, double sigma, double fx, double fy) {
    if (sigma < 1e-12) return {fx, fy};
    double x = (a * vx + b * vy) / sigma;
    double y = (c * vx + d * vy) / sigma;
    double n = std::hypot(x, y);
    if (n < 1e-12) return {fx, fy};
    return {x / n, y / n};
}

static Svd svd2(double a, double b, double c, double d) {
    double ata00 = a * a + c * c;
    double ata01 = a * b + c * d;
    double ata11 = b * b + d * d;
    double trace = ata00 + ata11;
    double det = ata00 * ata11 - ata01 * ata01;
    double disc = std::sqrt(std::max(0.0, trace * trace / 4.0 - det));
    double l0 = std::max(0.0, trace / 2.0 + disc);
    double l1 = std::max(0.0, trace / 2.0 - disc);
    double s0 = std::sqrt(l0), s1 = std::sqrt(l1);
    auto v0 = eigen_vector(ata00, ata01, ata11, l0);
    double v00 = v0.first, v10 = v0.second, v01 = -v10, v11 = v00;
    auto u0 = singular_column(a, b, c, d, v00, v10, s0, 1, 0);
    auto u1 = singular_column(a, b, c, d, v01, v11, s1, -u0.second, u0.first);
    if (s1 < 1e-12) u1 = {-u0.second, u0.first};
    return {u0.first, u1.first, u0.second, u1.second, s0, s1, v00, v01, v10, v11};
}

struct AnchorPair {
    double fx, fy, tx, ty, w;
};

struct Sim {
    bool ok;
    double tx, ty, yaw, scale;
};

static Sim fit_similarity(const vector<AnchorPair> &pairs, bool lock_scale) {
    vector<AnchorPair> rows;
    for (const auto &row : pairs) {
        if (row.w > 0 && is_finite(row.w)) rows.push_back(row);
    }
    if (rows.size() < 2) return {false, 0, 0, 0, 1};
    double wsum = 0, sx = 0, sy = 0, dx = 0, dy = 0;
    for (const auto &row : rows) {
        wsum += row.w;
        sx += row.w * row.fx;
        sy += row.w * row.fy;
        dx += row.w * row.tx;
        dy += row.w * row.ty;
    }
    if (wsum <= 0) return {false, 0, 0, 0, 1};
    double mx = sx / wsum, my = sy / wsum, nx = dx / wsum, ny = dy / wsum;
    double c00 = 0, c01 = 0, c10 = 0, c11 = 0, var_from = 0;
    for (const auto &row : rows) {
        double fx = row.fx - mx, fy = row.fy - my, tx = row.tx - nx, ty = row.ty - ny, w = row.w;
        c00 += w * tx * fx;
        c01 += w * tx * fy;
        c10 += w * ty * fx;
        c11 += w * ty * fy;
        var_from += w * (fx * fx + fy * fy);
    }
    c00 /= wsum;
    c01 /= wsum;
    c10 /= wsum;
    c11 /= wsum;
    var_from /= wsum;
    if (var_from < 1e-12) return {false, 0, 0, 0, 1};
    Svd svd = svd2(c00, c01, c10, c11);
    double det_u = svd.u00 * svd.u11 - svd.u01 * svd.u10;
    double det_v = svd.v00 * svd.v11 - svd.v01 * svd.v10;
    double reflect = det_u * det_v < 0 ? -1 : 1;
    double m00 = svd.v00, m01 = svd.v10, m10 = reflect * svd.v01, m11 = reflect * svd.v11;
    double r00 = svd.u00 * m00 + svd.u01 * m10;
    double r01 = svd.u00 * m01 + svd.u01 * m11;
    double r10 = svd.u10 * m00 + svd.u11 * m10;
    double r11 = svd.u10 * m01 + svd.u11 * m11;
    double scale = 1;
    if (!lock_scale) {
        double tr = svd.s0 + reflect * svd.s1;
        scale = tr <= 0 ? 1 : tr / var_from;
    }
    double rx = r00 * mx + r01 * my;
    double ry = r10 * mx + r11 * my;
    return {true, nx - scale * rx, ny - scale * ry, std::atan2(r10, r00), scale};
}

static std::pair<double, double> local_meters(double lat, double lon, double lat0, double lon0) {
    double north = (lat - lat0) * PI / 180.0 * EARTH_R;
    double east = (lon - lon0) * PI / 180.0 * EARTH_R * std::cos(lat0 * PI / 180.0);
    return {east, north};
}

static std::optional<std::pair<double, double>> venue_tie(double lat, double lon, const vector<VenueGps> &gps) {
    if (gps.empty() || !is_finite(lat) || !is_finite(lon)) return std::nullopt;
    const VenueGps &origin = gps[0];
    auto en = local_meters(lat, lon, origin.lat, origin.lon);
    if (gps.size() == 1) return std::pair<double, double>{origin.x + en.first, origin.y + en.second};
    vector<AnchorPair> pairs;
    for (const auto &row : gps) {
        if (!is_finite(row.lat) || !is_finite(row.lon) || !is_finite(row.x) || !is_finite(row.y)) continue;
        auto row_en = local_meters(row.lat, row.lon, origin.lat, origin.lon);
        double acc = is_finite(row.acc) && row.acc > 0 ? row.acc : 1;
        pairs.push_back({row_en.first, row_en.second, row.x, row.y, 1.0 / (acc * acc)});
    }
    Sim sim = pairs.size() >= 2 ? fit_similarity(pairs, false) : Sim{false, 0, 0, 0, 1};
    if (!sim.ok) return std::pair<double, double>{origin.x + en.first, origin.y + en.second};
    return sim_apply(sim.tx, sim.ty, sim.yaw, sim.scale, en.first, en.second);
}

static const Radio *surveyed(const Venue &venue, const std::optional<string> &mac) {
    if (!mac) return NULL;
    for (const Radio &radio : venue.radios) {
        if (!(radio.placed && !radio.estimate && is_finite(radio.x) && is_finite(radio.y))) continue;
        auto self = real_mac(radio.bssid);
        if (self && *self == *mac) return &radio;
        for (const string &member : radio.members) {
            auto mm = real_mac(member);
            if (mm && *mm == *mac) return &radio;
        }
    }
    return NULL;
}

static string normalize_uid(const string &raw) {
    string s = raw;
    if (s.size() >= 4 && (s[0] == 'n' || s[0] == 'N') && (s[1] == 'f' || s[1] == 'F') && (s[2] == 'c' || s[2] == 'C') && s[3] == ':') {
        s = s.substr(4);
    }
    string hex;
    for (char c : s) {
        if (c >= '0' && c <= '9') hex.push_back(c);
        else if (c >= 'a' && c <= 'f') hex.push_back(c);
        else if (c >= 'A' && c <= 'F') hex.push_back((char)(c - 'A' + 'a'));
    }
    if (hex.size() % 2 != 0) return "";
    size_t byte_count = hex.size() / 2;
    if (byte_count < 4 || byte_count > 10) return "";
    string out;
    for (size_t i = 0; i < hex.size(); i += 2) {
        if (i > 0) out.push_back(':');
        out.push_back(hex[i]);
        out.push_back(hex[i + 1]);
    }
    return out;
}

static string trim_str(const string &s) {
    size_t start = 0;
    while (start < s.size() && (unsigned char)s[start] <= ' ') start++;
    size_t end = s.size();
    while (end > start && (unsigned char)s[end - 1] <= ' ') end--;
    return s.substr(start, end - start);
}

static bool str_case_eq(const string &a, const string &b) {
    if (a.size() != b.size()) return false;
    for (size_t i = 0; i < a.size(); i++) {
        char ca = (a[i] >= 'A' && a[i] <= 'Z') ? (char)(a[i] - 'A' + 'a') : a[i];
        char cb = (b[i] >= 'A' && b[i] <= 'Z') ? (char)(b[i] - 'A' + 'a') : b[i];
        if (ca != cb) return false;
    }
    return true;
}

static bool match_anchor(const Line &line, const AnchorPoint &anchor) {
    string mark_uid = line.has_nfc_uid ? normalize_uid(line.nfc_uid) : "";
    string anc_nfc = trim_str(anchor.nfc);
    string anc_nfc_norm = normalize_uid(anc_nfc);
    if (!mark_uid.empty() && !anc_nfc_norm.empty() && mark_uid == anc_nfc_norm) {
        return true;
    }
    string label = line.has_mark_label ? trim_str(line.mark_label) : "";
    if (!anc_nfc.empty() && !label.empty()) {
        if (str_case_eq(label, anc_nfc)) return true;
        string label_norm = normalize_uid(label);
        if (!label_norm.empty() && !anc_nfc_norm.empty() && label_norm == anc_nfc_norm) return true;
    }
    string anc_qr = trim_str(anchor.qr);
    if (!anc_qr.empty() && !label.empty() && label == anc_qr) {
        return true;
    }
    string anc_id = trim_str(anchor.id);
    string anc_name = trim_str(anchor.name);
    if (!label.empty()) {
        if (!anc_id.empty() && label == anc_id) return true;
        if (!anc_name.empty() && label == anc_name) return true;
    }
    return false;
}

static const AnchorPoint *surveyed_anchor(const Venue &venue, const Line &line) {
    if (line.type != "mark") return NULL;
    for (const AnchorPoint &anchor : venue.anchors) {
        if (!(anchor.placed && !anchor.estimate && !anchor.other_floor && is_finite(anchor.x) && is_finite(anchor.y))) continue;
        if (match_anchor(line, anchor)) return &anchor;
    }
    return NULL;
}

static const AnchorPoint *other_floor_anchor(const Venue &venue, const Ref &key, const Line &line, const std::map<string, Venue> &venues) {
    if (line.type != "mark") return NULL;
    for (const AnchorPoint &anchor : venue.anchors) {
        if (!anchor.placed || anchor.estimate) continue;
        if (anchor.other_floor && match_anchor(line, anchor)) return &anchor;
    }
    for (const auto &item : venues) {
        if (item.first == key.level) continue;
        for (const AnchorPoint &anchor : item.second.anchors) {
            if (!(anchor.placed && !anchor.estimate && is_finite(anchor.x) && is_finite(anchor.y))) continue;
            if (match_anchor(line, anchor)) return &anchor;
        }
    }
    return NULL;
}

static std::pair<double, double> gps_world(const Line &line, double east, double north, const Venue &venue) {
    if (line.gps.ok && !venue.gps.empty()) {
        auto tied = venue_tie(line.gps.lat, line.gps.lon, venue.gps);
        if (tied) return *tied;
    }
    return {east, north};
}

static std::optional<std::pair<double, double>> paired_local(const Line &line, const vector<Line> &members, const string &frame) {
    auto own = place_sample(line);
    if (!own || own->key != frame) return std::nullopt;
    struct Row {
        const Line *line;
        Placed placed;
    };
    vector<Row> poses;
    for (const Line &row : members) {
        auto placed = place_sample(row);
        if (!placed || placed->key != frame) continue;
        poses.push_back({&row, *placed});
    }
    if (poses.empty()) return std::pair<double, double>{own->x, own->y};
    if (!line.gps.has_elapsed) {
        int64_t target = line.gps.has_time ? line.gps.time_ms : line.utc;
        const Row *nearest = &poses[0];
        int64_t best = std::llabs(poses[0].line->utc - target);
        for (const Row &row : poses) {
            int64_t d = std::llabs(row.line->utc - target);
            if (d < best) {
                best = d;
                nearest = &row;
            }
        }
        return std::pair<double, double>{nearest->placed.x, nearest->placed.y};
    }
    int64_t target = line.gps.elapsed * 1000LL;
    const Row *before = NULL;
    const Row *after = NULL;
    for (const Row &row : poses) {
        if (row.line->mono <= target && (before == NULL || row.line->mono >= before->line->mono)) before = &row;
        if (row.line->mono >= target && (after == NULL || row.line->mono <= after->line->mono)) after = &row;
    }
    if (before == NULL || after == NULL) return std::pair<double, double>{own->x, own->y};
    int64_t span = after->line->mono - before->line->mono;
    if (span > SOURCE_MAX_AGE_NS / 1000LL) return std::pair<double, double>{own->x, own->y};
    if (span <= 0) return std::pair<double, double>{before->placed.x, before->placed.y};
    double t = (double)(target - before->line->mono) / (double)span;
    return std::pair<double, double>{
        before->placed.x + (after->placed.x - before->placed.x) * t,
        before->placed.y + (after->placed.y - before->placed.y) * t,
    };
}

/** A gps record that holds the fix and not a pose. A fix stored on a pose line is not this. */
static bool detached_gps_fix(const Line &line) {
    if (line.type != "gps" || line.ar.ok || line.steps.ok) return false;
    auto own = place_sample(line);
    return own && own->key == "gps";
}

static int64_t mono_gap(const Line &a, const Line &b) {
    int64_t d = a.mono - b.mono;
    return d < 0 ? -d : d;
}

/**
 * The pose of [frame] at this fix.
 * No elapsed time uses the nearest sample inside two seconds.
 * A bracket wider than two seconds uses that nearest sample.
 */
static std::optional<std::pair<double, double>> pose_near(const Line &fix, const vector<Line> &poses, const string &frame) {
    struct Row {
        const Line *line;
        Placed placed;
    };
    vector<Row> rows;
    for (const Line &row : poses) {
        auto placed = place_sample(row);
        if (!placed || placed->key != frame) continue;
        rows.push_back({&row, *placed});
    }
    if (rows.empty()) return std::nullopt;
    const int64_t age = SOURCE_MAX_AGE_NS / 1000LL;
    if (!fix.gps.has_elapsed) {
        int64_t target = fix.gps.has_time ? fix.gps.time_ms : fix.utc;
        const Row *nearest = NULL;
        int64_t best = 0;
        for (const Row &row : rows) {
            if (mono_gap(*row.line, fix) > age) continue;
            int64_t d = std::llabs(row.line->utc - target);
            if (nearest == NULL || d < best) {
                nearest = &row;
                best = d;
            }
        }
        if (nearest == NULL) return std::nullopt;
        return std::pair<double, double>{nearest->placed.x, nearest->placed.y};
    }
    int64_t target = fix.gps.elapsed * 1000LL;
    const Row *before = NULL;
    const Row *after = NULL;
    for (const Row &row : rows) {
        if (row.line->mono <= target && (before == NULL || row.line->mono >= before->line->mono)) before = &row;
        if (row.line->mono >= target && (after == NULL || row.line->mono <= after->line->mono)) after = &row;
    }
    if (before != NULL && after != NULL) {
        int64_t span = after->line->mono - before->line->mono;
        if (span <= age) {
            if (span <= 0) return std::pair<double, double>{before->placed.x, before->placed.y};
            double t = (double)(target - before->line->mono) / (double)span;
            return std::pair<double, double>{
                before->placed.x + (after->placed.x - before->placed.x) * t,
                before->placed.y + (after->placed.y - before->placed.y) * t,
            };
        }
    }
    const Row *nearest = NULL;
    int64_t best = 0;
    for (const Row &row : rows) {
        int64_t d = mono_gap(*row.line, fix);
        if (d > age) continue;
        if (nearest == NULL || d < best) {
            nearest = &row;
            best = d;
        }
    }
    if (nearest == NULL) return std::nullopt;
    return std::pair<double, double>{nearest->placed.x, nearest->placed.y};
}

static void push_fix(vector<FixObs> &out, const Line &line, const Good &gps, double lx, double ly, const Venue &venue) {
    auto world = gps_world(line, gps.east, gps.north, venue);
    FixObs fix;
    fix.seq = line.seq;
    fix.utc = line.utc;
    fix.mono = line.mono;
    fix.lx = lx;
    fix.ly = ly;
    fix.east = world.first;
    fix.north = world.second;
    fix.acc = gps.acc;
    fix.diff = line.gps.source == "differential";
    fix.has_time = line.gps.has_time;
    fix.time_ms = line.gps.time_ms;
    fix.seqs = {line.seq};
    fix.vert = line.gps.vert;
    fix.alt = line.gps.alt;
    out.push_back(fix);
}

static string detached_anchor_frame(const Line &fix, const vector<Line> &lines);
static void append_detached_fixes(vector<FixObs> &out, const vector<Line> &members, const vector<Line> &lines, const string &frame, const Settings &settings, const Venue &venue);

static vector<FixObs> gps_observations(const vector<Line> &members, const Settings &settings, const Venue &venue, const string *frame, const vector<Line> &lines) {
    vector<FixObs> out;
    for (const Line &line : members) {
        auto gps = good_fix(line, settings);
        if (!gps) continue;
        auto own = place_sample(line);
        if (!own) continue;
        if (frame != NULL && own->key != *frame) continue;
        if (detached_gps_fix(line)) {
            string solved = frame != NULL ? *frame : own->key;
            if (detached_anchor_frame(line, lines) != solved) continue;
        }
        auto local = paired_local(line, members, own->key);
        if (!local) continue;
        push_fix(out, line, *gps, local->first, local->second, venue);
    }
    if (frame != NULL && *frame != "gps") append_detached_fixes(out, members, lines, *frame, settings, venue);
    return out;
}

static FixObs collapse_one(int64_t time, const vector<FixObs> &group) {
    const FixObs *local = &group[0];
    for (const FixObs &fix : group) {
        int64_t dl = std::llabs(local->utc - time);
        int64_t df = std::llabs(fix.utc - time);
        if (df < dl || (df == dl && fix.seq < local->seq)) local = &fix;
    }
    const FixObs *world = NULL;
    for (const FixObs &fix : group) {
        if (!fix.diff) continue;
        if (world == NULL) {
            world = &fix;
            continue;
        }
        int64_t dw = std::llabs(world->utc - time);
        int64_t df = std::llabs(fix.utc - time);
        if (df < dw || (df == dw && (fix.acc < world->acc || (fix.acc == world->acc && fix.seq < world->seq)))) world = &fix;
    }
    if (world == NULL) world = local;
    FixObs out = *local;
    out.east = world->east;
    out.north = world->north;
    out.acc = world->acc;
    out.diff = world->diff;
    out.has_time = true;
    out.time_ms = time;
    vector<int> seqs;
    int64_t min_u = group[0].utc, max_u = group[0].utc;
    for (const FixObs &fix : group) {
        seqs.push_back(fix.seq);
        min_u = std::min(min_u, fix.utc);
        max_u = std::max(max_u, fix.utc);
    }
    out.seqs = uniq_sorted(seqs);
    out.line_count = (int)group.size();
    out.span_ms = max_u - min_u;
    out.vert = world->vert;
    out.alt = world->alt;
    return out;
}

static vector<FixObs> collapse_times(const vector<FixObs> &fixes) {
    std::map<int64_t, vector<FixObs>> timed;
    vector<int64_t> order;
    vector<FixObs> apart;
    for (const FixObs &fix : fixes) {
        if (!fix.has_time) {
            apart.push_back(fix);
            continue;
        }
        if (!timed.count(fix.time_ms)) order.push_back(fix.time_ms);
        timed[fix.time_ms].push_back(fix);
    }
    vector<FixObs> out;
    for (int64_t time : order) out.push_back(collapse_one(time, timed[time]));
    out.insert(out.end(), apart.begin(), apart.end());
    return out;
}

static double indep_accuracy(const vector<FixObs> &fixes, double mean_e, double mean_n) {
    bool any = false;
    for (const auto &fix : fixes) {
        if (fix.acc > 0 && is_finite(fix.acc)) any = true;
    }
    vector<FixObs> used;
    for (const auto &fix : fixes) {
        if (!any || (fix.acc > 0 && is_finite(fix.acc))) used.push_back(fix);
    }
    if (used.empty()) return 0;
    if (!any) {
        double se = 0, sn = 0;
        for (const auto &fix : used) {
            se += (fix.east - mean_e) * (fix.east - mean_e);
            sn += (fix.north - mean_n) * (fix.north - mean_n);
        }
        return std::max(std::sqrt(se / used.size()), std::sqrt(sn / used.size()));
    }
    double sw = 0, se = 0, sn = 0;
    for (const auto &fix : used) {
        double w = 1.0 / (fix.acc * fix.acc);
        sw += w;
        se += w * (fix.east - mean_e) * (fix.east - mean_e);
        sn += w * (fix.north - mean_n) * (fix.north - mean_n);
    }
    if (sw == 0) return 0;
    double indep = 1.0 / std::sqrt(sw);
    return std::max(indep, std::max(std::sqrt(se / sw), std::sqrt(sn / sw)));
}

static Constraint stop_constraint(const vector<FixObs> &fixes, const Settings &settings) {
    vector<StopFix> packed(fixes.size());
    for (size_t i = 0; i < fixes.size(); i++) {
        const FixObs &fix = fixes[i];
        StopFix row{};
        row.east = fix.east;
        row.north = fix.north;
        row.alt = fix.alt.ok ? fix.alt.v : 0;
        row.sigma = fix.acc;
        row.v_sigma = fix.vert.ok ? fix.vert.v : 0;
        row.time_ms = fix.has_time ? fix.time_ms : fix.utc;
        row.has_sigma = fix.acc > 0 && is_finite(fix.acc);
        row.has_alt = fix.alt.ok;
        row.has_v_sigma = fix.vert.ok && fix.vert.v > 0;
        row.differential = fix.diff;
        packed[i] = row;
    }
    StopMean mean{};
    int rc = walk_stop_mean(packed.empty() ? NULL : packed.data(), (int)packed.size(), settings.stop_est ? 1 : 0, settings.tau, settings.min_fixes, &mean);
    bool mean_ok = rc == 0 && mean.ok;
    double east = 0, north = 0;
    if (mean_ok) {
        east = mean.east;
        north = mean.north;
    } else {
        for (const auto &fix : fixes) {
            east += fix.east;
            north += fix.north;
        }
        east /= (double)fixes.size();
        north /= (double)fixes.size();
    }
    double lx = 0, ly = 0;
    for (const auto &fix : fixes) {
        lx += fix.lx;
        ly += fix.ly;
    }
    lx /= (double)fixes.size();
    ly /= (double)fixes.size();
    double spread = 0;
    for (const auto &fix : fixes) spread = std::max(spread, std::hypot(fix.east - east, fix.north - north));
    double stored = mean_ok ? mean.accuracy : spread;
    double weight = mean_ok ? indep_accuracy(fixes, east, north) : spread;
    int64_t span = 0;
    if (mean_ok) span = (int64_t)(mean.span_s * 1000.0);
    else {
        int64_t mn = fixes[0].utc, mx = fixes[0].utc;
        for (const auto &fix : fixes) {
            mn = std::min(mn, fix.utc);
            mx = std::max(mx, fix.utc);
        }
        span = mx - mn;
    }
    int count = mean_ok ? std::max(1, (int)mean.n) : (int)fixes.size();
    vector<int> seqs;
    int64_t min_utc = fixes[0].utc;
    for (const auto &fix : fixes) {
        seqs.insert(seqs.end(), fix.seqs.begin(), fix.seqs.end());
        min_utc = std::min(min_utc, fix.utc);
    }
    seqs = uniq_sorted(seqs);
    Constraint c;
    c.seq = seqs.empty() ? fixes[0].seq : seqs[0];
    c.seqs = seqs;
    c.lx = lx;
    c.ly = ly;
    c.wx = east;
    c.wy = north;
    c.acc = weight;
    StopStats stats;
    stats.fix_count = count;
    stats.span_ms = span;
    stats.spread = spread;
    stats.accuracy = stored;
    stats.n_eff = mean_ok ? mean.n_eff : (double)count;
    stats.rho = mean_ok ? mean.rho : 0;
    if (mean_ok && mean.differential) stats.source = "differential";
    else stats.source = settings.stop_est ? "estimated" : "time";
    c.stop = stats;
    c.gps = true;
    c.utc = min_utc;
    c.still = true;
    if (mean.has_alt) c.vertical = D::yes(mean.vertical_accuracy);
    return c;
}

static Constraint moving_constraint(const FixObs &fix) {
    Constraint c;
    c.seq = fix.seqs.empty() ? fix.seq : *std::min_element(fix.seqs.begin(), fix.seqs.end());
    c.seqs = fix.seqs;
    c.lx = fix.lx;
    c.ly = fix.ly;
    c.wx = fix.east;
    c.wy = fix.north;
    c.acc = fix.acc;
    c.gps = true;
    c.utc = fix.has_time ? fix.time_ms : fix.utc;
    c.vertical = fix.vert;
    return c;
}

static Constraint lone_fix(const FixObs &fix) {
    Constraint c;
    c.seq = fix.seq;
    c.seqs = fix.seqs;
    c.lx = fix.lx;
    c.ly = fix.ly;
    c.wx = fix.east;
    c.wy = fix.north;
    c.acc = fix.acc;
    c.gps = true;
    c.utc = fix.utc;
    c.vertical = fix.vert;
    return c;
}

static Constraint join_neighbor(const Constraint &stop) { return stop; }

static vector<Constraint> assemble_gps(const vector<FixObs> &fixes, const vector<Line> &members, const Settings &settings) {
    vector<int> consumed;
    vector<Constraint> stops;
    vector<Line> positions;
    for (const Line &line : members) {
        if (line.type == "position") positions.push_back(line);
    }
    for (const Span &span : still_spans(positions)) {
        vector<FixObs> in_stop;
        for (const FixObs &fix : fixes) {
            if (!fix.has_time) continue;
            bool during = fix.mono >= span.a && fix.mono <= span.b;
            if (!during) {
                for (int seq : fix.seqs) {
                    if (contains_seq(span.seqs, seq)) during = true;
                }
            }
            if (during) in_stop.push_back(fix);
        }
        if (in_stop.size() < 2) continue;
        for (const FixObs &fix : in_stop) consumed.insert(consumed.end(), fix.seqs.begin(), fix.seqs.end());
        stops.push_back(stop_constraint(in_stop, settings));
    }
    vector<FixObs> ordered;
    for (const FixObs &fix : fixes) {
        if (fix.has_time) ordered.push_back(fix);
    }
    std::sort(ordered.begin(), ordered.end(), [](const FixObs &a, const FixObs &b) {
        if (a.utc != b.utc) return a.utc < b.utc;
        return a.seq < b.seq;
    });
    for (size_t index = 0; index < stops.size(); index++) {
        Constraint stop = stops[index];
        vector<FixObs> members_of;
        for (const FixObs &fix : ordered) {
            for (int seq : fix.seqs) {
                if (contains_seq(stop.seqs, seq)) {
                    members_of.push_back(fix);
                    break;
                }
            }
        }
        if (members_of.empty()) continue;
        int64_t min_u = members_of[0].utc, max_u = members_of[0].utc;
        for (const FixObs &fix : members_of) {
            min_u = std::min(min_u, fix.utc);
            max_u = std::max(max_u, fix.utc);
        }
        const FixObs *prev = NULL;
        const FixObs *next = NULL;
        for (const FixObs &fix : ordered) {
            bool used = false;
            for (int seq : fix.seqs) {
                if (contains_seq(consumed, seq)) used = true;
            }
            if (used) continue;
            if (fix.utc < min_u) prev = &fix;
            if (next == NULL && fix.utc > max_u) next = &fix;
        }
        (void)prev;
        (void)next;
        stops[index] = join_neighbor(stop);
    }
    vector<Constraint> out = stops;
    for (const FixObs &fix : ordered) {
        bool used = false;
        for (int seq : fix.seqs) {
            if (contains_seq(consumed, seq)) used = true;
        }
        if (!used) out.push_back(moving_constraint(fix));
    }
    for (const FixObs &fix : fixes) {
        if (!fix.has_time) out.push_back(lone_fix(fix));
    }
    return out;
}

struct Groups {
    vector<Ref> inserted;
    std::map<Ref, vector<Line>> by;
    std::map<Ref, int> first_seq;
};

struct Touched {
    std::map<Ref, Place> closed;
    std::map<Ref, Place> drawn;
};

Place solve_one(const Ref &key, const vector<Line> &members, const vector<Line> &lines, const std::map<string, Venue> &venues, const Settings &settings, const vector<Constraint> &shared, const std::map<Ref, Place> &known, bool opening);
Groups group_stretches(const vector<Line> &lines);
vector<Ref> order_groups(const Groups &groups);
std::map<Ref, bool> opening_set(const vector<Line> &lines);
vector<Constraint> shared_constraints(const Ref &key, const Groups &groups, const std::map<Ref, Place> &known, const std::map<string, Venue> &venues, const vector<Line> &lines);
bool placement_changed(const Place *prev, const Place &next);
std::map<Ref, Place> joint_placements(const vector<Line> &lines, const std::map<string, Venue> &venues, const Settings &settings, const vector<Ref> &order, const Groups &groups, const std::map<Ref, Place> &closed, const std::map<Ref, bool> *limit, const std::map<Ref, Place> &drawn);
Touched solve_touched(const vector<Line> &lines, const std::map<string, Venue> &venues, const Settings &settings, const std::set<int> &fresh, const std::map<Ref, Place> &closed_known, const std::map<Ref, Place> &drawn_known, const Groups *ready = NULL, const vector<Line> *fresh_lines = NULL, const std::map<Ref, bool> *ready_opening = NULL);

struct LiveKeep {
    Groups groups;
    vector<Line> side;
    std::map<Ref, bool> opening;
    std::map<string, std::pair<Ref, int>> open_run;
};

static std::unordered_map<string, LiveKeep> g_keep;
static const Groups *g_extra_groups = NULL;

struct RecentPose {
    Line line;
    string frame;
    int64_t mono;
};

/** Poses and fix attachments from the last SOURCE_MAX_AGE_NS. A fix keeps the frame it attached to. */
struct AnchorIndex {
    std::deque<RecentPose> poses;
    std::deque<Line> recent_fixes;
    std::unordered_map<int, string> frame_of;
    std::map<string, vector<Line>> fixes_for;
};

static AnchorIndex g_live_index;
static AnchorIndex g_batch_index;
static AnchorIndex *g_anchor_index = &g_live_index;

static string frame_from_ring(const Line &fix, const std::deque<RecentPose> &ring) {
    const int64_t age = SOURCE_MAX_AGE_NS / 1000LL;
    string best_ar;
    int64_t best_ar_d = 0;
    bool have_ar = false;
    bool have_steps = false;
    for (const RecentPose &row : ring) {
        if (row.line.seq == fix.seq || row.line.level != fix.level || source_run(row.line) != source_run(fix)) continue;
        int64_t d = mono_gap(row.line, fix);
        if (d > age) continue;
        if (row.frame.rfind("ar:", 0) == 0) {
            if (!have_ar || d < best_ar_d) {
                have_ar = true;
                best_ar_d = d;
                best_ar = row.frame;
            }
        } else if (row.frame == "steps" && !have_steps) {
            have_steps = true;
        }
    }
    if (have_ar) return best_ar;
    if (have_steps) return "steps";
    return "gps";
}

static void set_fix_frame(AnchorIndex &index, const Line &fix, const string &frame) {
    auto prev = index.frame_of.find(fix.seq);
    if (prev != index.frame_of.end() && prev->second == frame) return;
    if (prev != index.frame_of.end() && prev->second != "gps") {
        vector<Line> &bucket = index.fixes_for[prev->second];
        bucket.erase(std::remove_if(bucket.begin(), bucket.end(), [&](const Line &line) { return line.seq == fix.seq; }), bucket.end());
    }
    index.frame_of[fix.seq] = frame;
    if (frame != "gps") index.fixes_for[frame].push_back(fix);
}

static void anchor_index_add(AnchorIndex &index, const Line &line) {
    const int64_t age = SOURCE_MAX_AGE_NS / 1000LL;
    while (!index.poses.empty() && line.mono - index.poses.front().mono > age) index.poses.pop_front();
    while (!index.recent_fixes.empty() && line.mono - index.recent_fixes.front().mono > age) index.recent_fixes.pop_front();
    auto placed = place_sample(line);
    if (placed && placed->key != "gps") {
        index.poses.push_back(RecentPose{line, placed->key, line.mono});
        for (const Line &fix : index.recent_fixes) set_fix_frame(index, fix, frame_from_ring(fix, index.poses));
    }
    if (!detached_gps_fix(line)) return;
    index.recent_fixes.push_back(line);
    set_fix_frame(index, line, frame_from_ring(line, index.poses));
}

static void remember_for_anchor(const Line &line) { anchor_index_add(g_live_index, line); }

static void anchor_index_clear_live(void) { g_live_index = AnchorIndex(); }

static void anchor_index_begin(const vector<Line> &lines) {
    vector<const Line *> order;
    order.reserve(lines.size());
    for (const Line &line : lines) order.push_back(&line);
    std::sort(order.begin(), order.end(), [](const Line *a, const Line *b) {
        if (a->mono != b->mono) return a->mono < b->mono;
        return a->seq < b->seq;
    });
    g_batch_index = AnchorIndex();
    for (const Line *line : order) anchor_index_add(g_batch_index, *line);
    g_anchor_index = &g_batch_index;
}

static void anchor_index_end(void) { g_anchor_index = &g_live_index; }

struct AnchorBatch {
    explicit AnchorBatch(const vector<Line> &lines) { anchor_index_begin(lines); }
    ~AnchorBatch() { anchor_index_end(); }
};

/** A detached fix anchors AR within two seconds, else steps, else its own gps stretch. The ring, not every line. */
static string detached_anchor_frame(const Line &fix, const vector<Line> &lines) {
    (void)lines;
    auto it = g_anchor_index->frame_of.find(fix.seq);
    if (it != g_anchor_index->frame_of.end()) return it->second;
    return frame_from_ring(fix, g_anchor_index->poses);
}

static void append_detached_fixes(vector<FixObs> &out, const vector<Line> &members, const vector<Line> &lines, const string &frame, const Settings &settings, const Venue &venue) {
    (void)lines;
    if (members.empty()) return;
    const string run = source_run(members[0]);
    const string level = members[0].level;
    std::set<int> have;
    for (const FixObs &fix : out) have.insert(fix.seq);
    auto known = g_anchor_index->fixes_for.find(frame);
    if (known == g_anchor_index->fixes_for.end()) return;
    for (const Line &line : known->second) {
        if (!detached_gps_fix(line) || have.count(line.seq)) continue;
        if (line.level != level || source_run(line) != run) continue;
        if (detached_anchor_frame(line, lines) != frame) continue;
        auto gps = good_fix(line, settings);
        if (!gps) continue;
        auto local = pose_near(line, members, frame);
        if (!local) continue;
        push_fix(out, line, *gps, local->first, local->second, venue);
        have.insert(line.seq);
    }
}

static Venue venue_of(const std::map<string, Venue> &venues, const string &level) {
    auto it = venues.find(level);
    if (it == venues.end()) return Venue();
    return it->second;
}

static std::map<Ref, Place> solve_full(const vector<Line> &solving, const std::map<string, Venue> &venues, const Settings &settings) {
    Groups groups = group_stretches(solving);
    vector<Ref> order = order_groups(groups);
    std::map<Ref, bool> opening = opening_set(solving);
    std::map<Ref, Place> known;
    for (int round = 0; round < 6; round++) {
        std::map<Ref, Place> next;
        for (const Ref &key : order) {
            std::map<Ref, Place> so_far = known;
            for (const auto &item : next) so_far[item.first] = item.second;
            vector<Constraint> shared = shared_constraints(key, groups, so_far, venues, solving);
            const vector<Line> &members = groups.by[key];
            next[key] = solve_one(key, members, solving, venues, settings, shared, so_far, opening.count(key) != 0);
        }
        bool changed = false;
        for (const Ref &key : order) {
            const Place *prev = known.count(key) ? &known[key] : NULL;
            if (placement_changed(prev, next[key])) changed = true;
        }
        known = next;
        if (!changed) break;
    }
    return joint_placements(solving, venues, settings, order, groups, known, NULL, {});
}

static void inflate_file_times(vector<Line> &lines) {
    int64_t t0 = 0;
    for (const Line &line : lines) {
        if (line.type == "run" && line.utc > 0) {
            t0 = line.utc;
            break;
        }
    }
    for (Line &line : lines) {
        if (line.type == "run" || line.type == "level") continue;
        if (line.utc != 0) continue;
        if (line.mono == 0) continue;
        line.utc = t0 + line.mono / 1000;
    }
}

static void inflate_file_gps(vector<Line> &lines) {
    std::map<string, std::pair<double, double>> origins;
    for (const Line &line : lines) {
        if (line.type != "level" || !line.east.ok || !line.north.ok || line.level.empty()) continue;
        origins[line.level] = {line.east.v, line.north.v};
    }
    for (Line &line : lines) {
        if (line.type != "scan" && line.type != "scan_fill" && line.type != "position") continue;
        if (line.east.ok && line.north.ok) continue;
        if (!line.gps.ok || !is_finite(line.gps.lat) || !is_finite(line.gps.lon)) continue;
        double lat0 = line.gps.lat;
        double lon0 = line.gps.lon;
        auto it = origins.find(line.level);
        if (it != origins.end()) {
            lat0 = it->second.first;
            lon0 = it->second.second;
        }
        auto en = local_meters(line.gps.lat, line.gps.lon, lat0, lon0);
        line.east = D::yes(en.first);
        line.north = D::yes(en.second);
    }
}

static void inflate_file_lines(vector<Line> &lines) {
    inflate_file_times(lines);
    inflate_file_gps(lines);
}

#include "walk_place_fit.inc"
#include "walk_place_joint.inc"
#include "walk_place_api.inc"
