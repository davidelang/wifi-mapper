static Val *vi32(int x) {
    Val *v = val_new(BAG_I32);
    if (v) v->i = x;
    return v;
}
static Val *vi64(int64_t x) {
    Val *v = val_new(BAG_I64);
    if (v) v->i = x;
    return v;
}
static Val *vf(double x) {
    Val *v = val_new(BAG_F64);
    if (v) v->d = x;
    return v;
}
static Val *vb(bool x) {
    Val *v = val_new(BAG_BOOL);
    if (v) v->i = x ? 1 : 0;
    return v;
}
static Val *vs(const string &s) {
    Val *v = val_new(BAG_STR);
    if (v == NULL) return NULL;
    v->s = (char *)std::malloc(s.size() + 1);
    if (v->s == NULL) return v;
    std::memcpy(v->s, s.data(), s.size() + 1);
    return v;
}
static Val *vmap() { return val_new(BAG_MAP); }
static Val *vlist() { return val_new(BAG_LIST); }
static void ladd(Val *list, Val *child) {
    if (list == NULL || child == NULL) {
        val_free(child);
        return;
    }
    Val **next = (Val **)std::realloc(list->kids, (size_t)(list->nkids + 1) * sizeof(Val *));
    if (next == NULL) {
        val_free(child);
        return;
    }
    list->kids = next;
    list->kids[list->nkids++] = child;
}
static void put_d(Val *m, const char *k, D d) {
    if (m && d.ok && is_finite(d.v)) val_put(m, k, vf(d.v));
}
static void put_opt_s(Val *m, const char *k, const std::optional<string> &s) {
    if (m && s && !s->empty()) val_put(m, k, vs(*s));
}

static Val *place_bag(const Place &p) {
    Val *m = vmap();
    val_put(m, "version", vi32(p.version));
    val_put(m, "frame", vs(p.frame));
    val_put(m, "grade", vs(p.grade));
    val_put(m, "tx", vf(p.tx));
    val_put(m, "ty", vf(p.ty));
    val_put(m, "scale", vf(p.scale));
    Val *seqs = vlist();
    for (int seq : p.seqs) ladd(seqs, vi32(seq));
    val_put(m, "seqs", seqs);
    put_d(m, "yaw_rad", p.yaw);
    put_d(m, "residual_m", p.residual);
    put_d(m, "rejected_scale", p.rejected_scale);
    put_d(m, "field_ut", p.field_ut);
    put_d(m, "heading_spread_rad", p.heading_spread);
    if (p.fix_count) val_put(m, "fix_count", vi32(*p.fix_count));
    if (p.span_ms) val_put(m, "span_ms", vi64(*p.span_ms));
    put_d(m, "spread_m", p.spread);
    put_d(m, "accuracy_m", p.accuracy);
    if (p.compass_rejected && *p.compass_rejected) val_put(m, "compass_rejected", vb(true));
    put_opt_s(m, "reject_reason", p.reject_reason);
    if (!p.rejected.empty()) {
        Val *rows = vlist();
        for (const Reject &row : p.rejected) {
            Val *item = vmap();
            val_put(item, "seq", vi32(row.seq));
            val_put(item, "residual_m", vf(row.residual));
            put_opt_s(item, "reason", row.reason);
            ladd(rows, item);
        }
        val_put(m, "rejected_seq", rows);
    }
    if (!p.nodes.empty()) {
        Val *rows = vlist();
        for (const Node &node : p.nodes) {
            Val *item = vmap();
            val_put(item, "x", vf(node.x));
            val_put(item, "y", vf(node.y));
            val_put(item, "offset_m", vf(node.offset));
            put_opt_s(item, "bssid", node.bssid);
            put_opt_s(item, "address", node.address);
            ladd(rows, item);
        }
        val_put(m, "nodes", rows);
    }
    put_d(m, "rssi_offset_db", p.rssi_offset);
    put_opt_s(m, "near_label", p.near);
    if (p.bridge && *p.bridge) val_put(m, "bridge", vb(true));
    put_opt_s(m, "into", p.into);
    put_opt_s(m, "geometry", p.geometry);
    put_d(m, "heading_drift_rad_per_m", p.heading_drift);
    if (p.moving_count) val_put(m, "moving_count", vi32(*p.moving_count));
    put_d(m, "vertical_accuracy_m", p.vertical);
    put_d(m, "stop_n_eff", p.stop_n_eff);
    put_d(m, "stop_rho", p.stop_rho);
    put_opt_s(m, "stop_source", p.stop_source);
    return m;
}

static Val *solved_row(const Ref &key, const Place &place) {
    Val *row = vmap();
    val_put(row, "run", vs(key.run));
    val_put(row, "level", vs(key.level));
    val_put(row, "placement", place_bag(place));
    return row;
}

static int bag_out(Val *root, uint8_t **out, int *out_len) {
    Buf buf;
    buf_init(&buf);
    int rc = val_to_bag(root, &buf);
    val_free(root);
    if (rc != 0) {
        buf_free(&buf);
        return WALK_ENCODE;
    }
    *out = buf.p;
    *out_len = buf.n;
    return WALK_OK;
}

static void inherit_context(vector<Line> &lines) {
    string cur_device, cur_run, cur_level;
    for (Line &line : lines) {
        if (line.type == "run") {
            if (!line.device.empty()) cur_device = line.device;
            if (!line.run.empty()) cur_run = line.run;
            if (!line.level.empty()) cur_level = line.level;
        } else if (line.type == "level") {
            if (!line.device.empty()) cur_device = line.device;
            if (!line.run.empty()) cur_run = line.run;
            if (!line.level.empty()) cur_level = line.level;
        } else {
            if (line.device.empty() && !cur_device.empty()) line.device = cur_device;
            if (line.run.empty() && !cur_run.empty()) line.run = cur_run;
            if (line.level.empty() && !cur_level.empty()) line.level = cur_level;
        }
    }
}

static vector<Line> lines_of_list(const Val *list, const char *type_override) {
    vector<Line> out;
    if (list == NULL || list->tag != BAG_LIST) return out;
    for (int i = 0; i < list->nkids; i++) out.push_back(line_from_val(list->kids[i], type_override));
    inherit_context(out);
    return out;
}

static vector<string> strs_of(const Val *list) {
    vector<string> out;
    if (list == NULL || list->tag != BAG_LIST) return out;
    for (int i = 0; i < list->nkids; i++) {
        const Val *v = list->kids[i];
        if (v && v->tag == BAG_STR && v->s) out.push_back(v->s);
    }
    return out;
}

static Venue venue_of_bag(const Val *m) {
    Venue venue;
    const Val *radios = getm(m, "radios");
    if (radios && radios->tag == BAG_LIST) {
        for (int i = 0; i < radios->nkids; i++) {
            const Val *row = radios->kids[i];
            if (row == NULL || row->tag != BAG_MAP) continue;
            Radio radio;
            bool ok = false;
            radio.bssid = gets(row, "bssid", &ok);
            radio.members = strs_of(getm(row, "members"));
            radio.x = as_f(getm(row, "x"), &ok);
            radio.y = as_f(getm(row, "y"), &ok);
            radio.radius = as_f(getm(row, "radius_m"), &ok);
            radio.estimate = getb(row, "estimate");
            radio.placed = getm(row, "placed") ? getb(row, "placed") : true;
            venue.radios.push_back(radio);
        }
    }
    const Val *gps = getm(m, "gps");
    if (gps && gps->tag == BAG_LIST) {
        for (int i = 0; i < gps->nkids; i++) {
            const Val *row = gps->kids[i];
            if (row == NULL || row->tag != BAG_MAP) continue;
            bool ok = false;
            VenueGps fix;
            fix.lat = as_f(getm(row, "lat"), &ok);
            fix.lon = as_f(getm(row, "lon"), &ok);
            fix.acc = as_f(getm(row, "accuracy_m"), &ok);
            if (!ok) fix.acc = 1;
            fix.x = as_f(getm(row, "x"), &ok);
            fix.y = as_f(getm(row, "y"), &ok);
            venue.gps.push_back(fix);
        }
    }
    const Val *anchors = getm(m, "anchors");
    if (anchors && anchors->tag == BAG_LIST) {
        for (int i = 0; i < anchors->nkids; i++) {
            const Val *row = anchors->kids[i];
            if (row == NULL || row->tag != BAG_MAP) continue;
            AnchorPoint anchor;
            bool ok = false;
            anchor.id = gets(row, "id", &ok);
            anchor.name = gets(row, "name", &ok);
            anchor.nfc = gets(row, "nfc", &ok);
            anchor.qr = gets(row, "qr", &ok);
            anchor.x = as_f(getm(row, "x"), &ok);
            anchor.y = as_f(getm(row, "y"), &ok);
            anchor.radius = as_f(getm(row, "radius_m"), &ok);
            if (!ok) anchor.radius = 0.5;
            anchor.estimate = getb(row, "estimate");
            anchor.placed = getm(row, "placed") ? getb(row, "placed") : true;
            anchor.other_floor = getb(row, "other_floor");
            venue.anchors.push_back(anchor);
        }
    }
    return venue;
}

static std::map<string, Venue> venues_of(const Val *root) {
    std::map<string, Venue> out;
    const Val *list = getm(root, "venues");
    if (list == NULL || list->tag != BAG_LIST) return out;
    for (int i = 0; i < list->nkids; i++) {
        const Val *row = list->kids[i];
        if (row == NULL || row->tag != BAG_MAP) continue;
        bool ok = false;
        string level = gets(row, "level", &ok);
        out[level] = venue_of_bag(row);
    }
    return out;
}

static void take_d(Settings &s, const Val *m, const char *k, double Settings::*field) {
    D d = getd(m, k);
    if (d.ok) s.*field = d.v;
}
static void take_i(Settings &s, const Val *m, const char *k, int Settings::*field) {
    bool ok = false;
    int64_t n = geti(m, k, &ok);
    if (ok) s.*field = (int)n;
}

static Settings settings_of(const Val *root) {
    Settings s;
    const Val *m = getm(root, "settings");
    if (m == NULL || m->tag != BAG_MAP) return s;
    take_d(s, m, "gps_anchor_m", &Settings::gps_anchor);
    take_d(s, m, "step_drift_m", &Settings::step_drift);
    take_d(s, m, "move_notice_m", &Settings::move_notice);
    take_d(s, m, "arcore_scale_min", &Settings::ar_min);
    take_d(s, m, "arcore_scale_max", &Settings::ar_max);
    take_d(s, m, "gps_pair_factor", &Settings::gps_pair);
    take_d(s, m, "direction_disagree_deg", &Settings::disagree);
    take_d(s, m, "outlier_sigma", &Settings::outlier);
    take_d(s, m, "unknown_z_m", &Settings::unknown_z);
    take_d(s, m, "venue_max_m", &Settings::venue_max);
    take_d(s, m, "rtt_max_stddev_m", &Settings::rtt_std);
    take_i(s, m, "rtt_min_successes", &Settings::rtt_min_succ);
    take_d(s, m, "rtt_max_m", &Settings::rtt_max);
    take_d(s, m, "fit_strong_m", &Settings::fit_strong);
    take_d(s, m, "fit_weak_m", &Settings::fit_weak);
    take_d(s, m, "residual_solid_m", &Settings::res_solid);
    take_d(s, m, "residual_strong_m", &Settings::res_strong);
    take_d(s, m, "residual_weak_m", &Settings::res_weak);
    take_d(s, m, "uwb_max_error_m", &Settings::uwb_err);
    take_i(s, m, "uwb_min_count", &Settings::uwb_min);
    take_d(s, m, "uwb_off_axis_deg", &Settings::uwb_off);
    take_d(s, m, "uwb_angle_weight", &Settings::uwb_angle);
    take_d(s, m, "uwb_module_offset_m", &Settings::uwb_module_offset);
    take_d(s, m, "uwb_module_offset_sigma_m", &Settings::uwb_module_offset_sigma);
    take_d(s, m, "uwb_phone_offset_m", &Settings::uwb_phone_offset);
    take_d(s, m, "uwb_phone_offset_sigma_m", &Settings::uwb_phone_offset_sigma);
    take_d(s, m, "rtt_offset_m", &Settings::rtt_offset);
    take_d(s, m, "rtt_offset_sigma_m", &Settings::rtt_offset_sigma);
    take_d(s, m, "phone_height_m", &Settings::phone_height);
    take_d(s, m, "phone_height_sigma_m", &Settings::phone_height_sigma);
    take_d(s, m, "tri_degen_err_m", &Settings::tri_degen_err);
    take_d(s, m, "uwb_angle_sigma_deg", &Settings::uwb_angle_sigma_deg);
    take_d(s, m, "rtt_noise_floor_m", &Settings::rtt_noise_floor);
    take_d(s, m, "uwb_phone_noise_floor_m", &Settings::uwb_phone_noise_floor);
    take_d(s, m, "uwb_module_noise_floor_m", &Settings::uwb_module_noise_floor);
    take_d(s, m, "tri_drift_slope_sigma", &Settings::tri_drift_slope_sigma);
    take_i(s, m, "tri_3d_min_ranges", &Settings::tri_3d_min_ranges);
    take_d(s, m, "tri_3d_min_z_spread_m", &Settings::tri_3d_min_z_spread);
    take_d(s, m, "tri_mirror_motion_max_m", &Settings::tri_mirror_motion_max);
    take_i(s, m, "rssi_min_aps", &Settings::rssi_aps);
    take_i(s, m, "rssi_min_dbm", &Settings::rssi_dbm);
    take_d(s, m, "rssi_agree_db", &Settings::rssi_agree);
    take_d(s, m, "field_ut_min", &Settings::field_min);
    take_d(s, m, "field_ut_max", &Settings::field_max);
    take_d(s, m, "gps_residual_rms", &Settings::gps_rms);
    if (getm(m, "stop_corr_estimated")) s.stop_est = getb(m, "stop_corr_estimated");
    take_d(s, m, "gps_corr_time_s", &Settings::tau);
    take_i(s, m, "stop_corr_min_fixes", &Settings::min_fixes);
    return s;
}

static Place place_of_bag(const Val *m) {
    Place p;
    if (m == NULL || m->tag != BAG_MAP) return p;
    bool ok = false;
    p.version = (int)geti(m, "version", &ok);
    p.frame = gets(m, "frame", &ok);
    p.grade = gets(m, "grade", &ok);
    if (p.grade.empty()) p.grade = GRADE_UNPLACED;
    p.tx = as_f(getm(m, "tx"), &ok);
    p.ty = as_f(getm(m, "ty"), &ok);
    D scale = getd(m, "scale");
    p.scale = scale.ok ? scale.v : 1;
    const Val *seqs = getm(m, "seqs");
    if (seqs && seqs->tag == BAG_LIST) {
        for (int i = 0; i < seqs->nkids; i++) {
            bool hk = false;
            p.seqs.push_back((int)as_f(seqs->kids[i], &hk));
        }
    }
    p.yaw = getd(m, "yaw_rad");
    p.residual = getd(m, "residual_m");
    p.rejected_scale = getd(m, "rejected_scale");
    p.field_ut = getd(m, "field_ut");
    p.heading_spread = getd(m, "heading_spread_rad");
    bool hk = false;
    int64_t n = geti(m, "fix_count", &hk);
    if (hk) p.fix_count = (int)n;
    n = geti(m, "span_ms", &hk);
    if (hk) p.span_ms = n;
    p.spread = getd(m, "spread_m");
    p.accuracy = getd(m, "accuracy_m");
    if (getb(m, "compass_rejected")) p.compass_rejected = true;
    string reason = gets(m, "reject_reason", &ok);
    if (ok) p.reject_reason = reason;
    const Val *rejected = getm(m, "rejected_seq");
    if (rejected && rejected->tag == BAG_LIST) {
        for (int i = 0; i < rejected->nkids; i++) {
            const Val *row = rejected->kids[i];
            if (row == NULL || row->tag != BAG_MAP) continue;
            Reject item;
            item.seq = (int)geti(row, "seq", &hk);
            item.residual = as_f(getm(row, "residual_m"), &ok);
            string why = gets(row, "reason", &ok);
            if (ok) item.reason = why;
            p.rejected.push_back(item);
        }
    }
    const Val *nodes = getm(m, "nodes");
    if (nodes && nodes->tag == BAG_LIST) {
        for (int i = 0; i < nodes->nkids; i++) {
            const Val *row = nodes->kids[i];
            if (row == NULL || row->tag != BAG_MAP) continue;
            Node node;
            string bssid = gets(row, "bssid", &ok);
            if (ok) node.bssid = bssid;
            string address = gets(row, "address", &ok);
            if (ok) node.address = address;
            node.x = as_f(getm(row, "x"), &ok);
            node.y = as_f(getm(row, "y"), &ok);
            node.offset = as_f(getm(row, "offset_m"), &ok);
            p.nodes.push_back(node);
        }
    }
    p.rssi_offset = getd(m, "rssi_offset_db");
    string near = gets(m, "near_label", &ok);
    if (ok) p.near = near;
    if (getb(m, "bridge")) p.bridge = true;
    string into = gets(m, "into", &ok);
    if (ok) p.into = into;
    string geometry = gets(m, "geometry", &ok);
    if (ok) p.geometry = geometry;
    p.heading_drift = getd(m, "heading_drift_rad_per_m");
    n = geti(m, "moving_count", &hk);
    if (hk) p.moving_count = (int)n;
    p.vertical = getd(m, "vertical_accuracy_m");
    p.stop_n_eff = getd(m, "stop_n_eff");
    p.stop_rho = getd(m, "stop_rho");
    string source = gets(m, "stop_source", &ok);
    if (ok) p.stop_source = source;
    return p;
}

static std::map<Ref, Place> places_of(const Val *root, const char *key) {
    std::map<Ref, Place> out;
    const Val *list = getm(root, key);
    if (list == NULL || list->tag != BAG_LIST) return out;
    for (int i = 0; i < list->nkids; i++) {
        const Val *row = list->kids[i];
        if (row == NULL || row->tag != BAG_MAP) continue;
        bool ok = false;
        Place place = place_of_bag(getm(row, "placement"));
        Ref ref{gets(row, "run", &ok), gets(row, "level", &ok), place.frame};
        out[ref] = place;
    }
    return out;
}

static std::set<int> ints_of(const Val *list) {
    std::set<int> out;
    if (list == NULL || list->tag != BAG_LIST) return out;
    for (int i = 0; i < list->nkids; i++) {
        bool ok = false;
        out.insert((int)as_f(list->kids[i], &ok));
    }
    return out;
}

static uint32_t ru32b(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}
static int ru16b(const uint8_t *p) { return p[0] | (p[1] << 8); }

static void apply_scan_fill(Line &scan, const Line &fill) {
    if (fill.has_loc) {
        scan.has_loc = true;
        scan.gps = fill.gps;
        scan.ar = fill.ar;
        scan.steps = fill.steps;
        scan.uwb = fill.uwb;
        scan.heading = fill.heading;
        scan.step_drift = fill.step_drift;
        scan.east = fill.east;
        scan.north = fill.north;
        scan.good_source = fill.good_source;
        if (!fill.good_source.empty()) scan.unplaced = false;
    }
    if (fill.compass_heading.ok) scan.compass_heading = fill.compass_heading;
    if (fill.compass_uncertainty.ok) scan.compass_uncertainty = fill.compass_uncertainty;
    for (const Obs &extra : fill.bssids) {
        if (!extra.rtt.ok) continue;
        for (Obs &obs : scan.bssids) {
            if (obs.bssid == extra.bssid) obs.rtt = extra.rtt;
        }
    }
}

static vector<Line> merge_scan_fills(vector<Line> raw) {
    std::map<int, Line> fills;
    for (const Line &line : raw) {
        if (line.type == "scan_fill") fills[line.seq] = line;
    }
    if (fills.empty()) return raw;
    vector<Line> out;
    out.reserve(raw.size());
    for (Line line : raw) {
        if (line.type == "scan_fill") continue;
        auto it = fills.find(line.seq);
        if (line.type == "scan" && it != fills.end()) apply_scan_fill(line, it->second);
        out.push_back(line);
    }
    return out;
}

static vector<Line> lines_from_records(const uint8_t *p, int n) {
    vector<Line> out;
    if (p == NULL || n < 4) return out;
    uint32_t count = ru32b(p);
    int off = 4;
    for (uint32_t i = 0; i < count; i++) {
        if (off + 2 > n) break;
        int name_len = ru16b(p + off);
        off += 2;
        if (name_len < 0 || off + name_len + 4 > n) break;
        string name((const char *)p + off, (size_t)name_len);
        off += name_len;
        uint32_t bag_len = ru32b(p + off);
        off += 4;
        if (off + (int)bag_len > n) break;
        Val *val = NULL;
        int used = 0;
        if (bag_parse(p + off, (int)bag_len, &val, &used) == 0) out.push_back(line_from_val(val, name.c_str()));
        val_free(val);
        off += (int)bag_len;
    }
    inherit_context(out);
    inflate_file_lines(out);
    return merge_scan_fills(out);
}

static int lines_from_reader(WalkRead *reader, vector<Line> *out) {
    uint8_t *bytes = NULL;
    int n = 0;
    int rc;
    if (reader == NULL || out == NULL) {
        walk_read_close(reader);
        return WALK_IO;
    }
    rc = walk_read_bags(reader, &bytes, &n);
    walk_read_close(reader);
    if (rc != WALK_OK) return rc;
    *out = lines_from_records(bytes, n);
    std::free(bytes);
    return WALK_OK;
}

/* The caller's descriptor stays open. A failed read is not an empty walk. */
static int lines_from_fd(int fd, vector<Line> *out) {
    int owned;
    WalkRead *reader = NULL;
    if (fd < 0 || out == NULL) return WALK_IO;
    owned = dup(fd);
    if (owned < 0) return WALK_IO;
    if (walk_read_open_fd(&reader, owned) != WALK_OK) return WALK_IO;
    return lines_from_reader(reader, out);
}

static int lines_from_path_open(const string &path, vector<Line> *out) {
    WalkRead *reader = NULL;
    if (out == NULL || path.empty()) return WALK_IO;
    {
        std::lock_guard<std::mutex> lock(g_mu);
        if (g_open.count(path)) {
            *out = g_lines[path];
            return WALK_OK;
        }
    }
    if (walk_read_open(&reader, path.c_str()) != WALK_OK) return WALK_IO;
    return lines_from_reader(reader, out);
}

static vector<Line> lines_for_path(const string &path) {
    vector<Line> lines;
    if (lines_from_path_open(path, &lines) != WALK_OK) return {};
    return lines;
}

static vector<Line> prepare_lines(vector<Line> lines, const vector<Line> *raw) {
    lines = splice_raw(lines, raw);
    lines = carried(lines);
    inflate_file_times(lines);
    inflate_file_gps(lines);
    return lines;
}

static int solve_prepared(const vector<Line> &lines, const std::map<string, Venue> &venues, const Settings &settings, const Val *root, uint8_t **out, int *out_len) {
    AnchorBatch batch(lines);
    (void)batch;
    bool ok = false;
    string mode = gets(root, "mode", &ok);
    if (mode == "touched") {
        Touched touched = solve_touched(lines, venues, settings, ints_of(getm(root, "fresh")), places_of(root, "closed"), places_of(root, "drawn"));
        Val *bag = vmap();
        Val *closed = vlist();
        Val *drawn = vlist();
        for (const auto &item : touched.closed) ladd(closed, solved_row(item.first, item.second));
        for (const auto &item : touched.drawn) ladd(drawn, solved_row(item.first, item.second));
        val_put(bag, "closed", closed);
        val_put(bag, "drawn", drawn);
        return bag_out(bag, out, out_len);
    }
    std::map<Ref, Place> solved = solve_full(lines, venues, settings);
    vector<Ref> order = order_groups(group_stretches(lines));
    Val *bag = vmap();
    Val *rows = vlist();
    for (const Ref &key : order) {
        auto it = solved.find(key);
        if (it != solved.end()) ladd(rows, solved_row(key, it->second));
    }
    val_put(bag, "solved", rows);
    return bag_out(bag, out, out_len);
}

struct LiveCtx {
    string device, run, level;
};
static std::unordered_map<string, LiveCtx> g_cur_ctx;
static std::unordered_map<string, std::map<int, Line>> g_scan_fills;

/* Latest scan_fill for one seq. Applied on the next live solve, under g_mu. */
extern "C" void walk_place_apply_fill(void *walk, const uint8_t *bag, int bag_len) {
    if (walk == NULL || bag == NULL || bag_len < 0) return;
    Val *val = NULL;
    int used = 0;
    if (bag_parse(bag, bag_len, &val, &used) != 0 || val == NULL) return;
    Line line = line_from_val(val, "scan_fill");
    val_free(val);
    std::lock_guard<std::mutex> lock(g_mu);
    auto it = g_walk_path.find(walk);
    if (it == g_walk_path.end()) return;
    g_scan_fills[it->second][line.seq] = std::move(line);
}

/* Copy queued fills onto the scan in g_lines, and onto a side row already consumed. Caller holds g_mu. */
static vector<Line> apply_pending_scan_fills(const string &path) {
    vector<Line> revived;
    auto pending = g_scan_fills.find(path);
    if (pending == g_scan_fills.end()) return revived;
    auto lines_it = g_lines.find(path);
    if (lines_it == g_lines.end()) return revived;
    size_t consumed = 0;
    auto mark = g_live_at.find(path);
    if (mark != g_live_at.end()) consumed = mark->second;
    if (consumed > lines_it->second.size()) consumed = lines_it->second.size();
    LiveKeep *live = nullptr;
    auto kept = g_keep.find(path);
    if (kept != g_keep.end()) live = &kept->second;
    std::map<int, Line> left;
    for (const auto &item : pending->second) {
        bool matched = false;
        for (size_t i = 0; i < lines_it->second.size(); i++) {
            Line &scan = lines_it->second[i];
            if (scan.type != "scan" || scan.seq != item.first) continue;
            apply_scan_fill(scan, item.second);
            matched = true;
            if (i < consumed) {
                if (live != nullptr) {
                    for (Line &aside : live->side) {
                        if (aside.type == "scan" && aside.seq == item.first) apply_scan_fill(aside, item.second);
                    }
                }
                revived.push_back(scan);
            }
        }
        if (!matched) left[item.first] = item.second;
    }
    if (left.empty()) g_scan_fills.erase(pending);
    else pending->second.swap(left);
    return revived;
}

extern "C" void walk_place_bind(void *walk, const char *path) {
    if (walk == NULL || path == NULL) return;
    std::lock_guard<std::mutex> lock(g_mu);
    string key(path);
    g_walk_path[walk] = key;
    g_open[key] += 1;
    if (!g_lines.count(key)) g_lines[key] = {};
}

extern "C" void walk_place_unbind(void *walk) {
    if (walk == NULL) return;
    std::lock_guard<std::mutex> lock(g_mu);
    auto it = g_walk_path.find(walk);
    if (it == g_walk_path.end()) return;
    string key = it->second;
    g_walk_path.erase(it);
    auto open = g_open.find(key);
    if (open == g_open.end()) return;
    open->second -= 1;
    if (open->second <= 0) {
        g_open.erase(open);
        g_lines.erase(key);
        g_keep.erase(key);
        g_live_at.erase(key);
        g_scan_fills.erase(key);
        g_cur_ctx.erase(key);
        anchor_index_clear_live();
    }
}

static void push_synthetics(vector<Line> &dst, const Line &line) {
    if (line.type != "scan") return;
    int n = 0;
    for (const Obs &obs : line.bssids) {
        if (!obs.rtt.ok) continue;
        n += 1;
        Line copy = line;
        copy.seq = 1000000000 + line.seq * 1000 + n;
        copy.type = "rtt";
        copy.bssids.clear();
        copy.rtt = obs.rtt;
        copy.rtt_bssid = obs.bssid;
        copy.has_rtt_bssid = true;
        dst.push_back(std::move(copy));
    }
    for (const Uwb &sight : line.uwb) {
        n += 1;
        Line copy = line;
        copy.seq = 1000000000 + line.seq * 1000 + n;
        copy.type = "uwb";
        copy.bssids.clear();
        copy.uwb_result = sight;
        copy.uwb.clear();
        dst.push_back(std::move(copy));
    }
}

extern "C" void walk_place_note(void *walk, const char *type, const uint8_t *bag, int bag_len) {
    if (walk == NULL || type == NULL || bag == NULL || bag_len < 0) return;
    Val *val = NULL;
    int used = 0;
    if (bag_parse(bag, bag_len, &val, &used) != 0) return;
    Line line = line_from_val(val, type);
    val_free(val);
    std::lock_guard<std::mutex> lock(g_mu);
    auto it = g_walk_path.find(walk);
    if (it != g_walk_path.end()) {
        LiveCtx &ctx = g_cur_ctx[it->second];
        if (line.type == "run" || line.type == "level") {
            if (!line.device.empty()) ctx.device = line.device;
            if (!line.run.empty()) ctx.run = line.run;
            if (!line.level.empty()) ctx.level = line.level;
        } else {
            if (line.device.empty() && !ctx.device.empty()) line.device = ctx.device;
            if (line.run.empty() && !ctx.run.empty()) line.run = ctx.run;
            if (line.level.empty() && !ctx.level.empty()) line.level = ctx.level;
        }
    }
    remember_for_anchor(line);
    if (it == g_walk_path.end()) return;
    const string &path = it->second;
    g_lines[path].push_back(line);
    push_synthetics(g_lines[path], g_lines[path].back());
}

extern "C" int walk_place_solve(const uint8_t *bag, int bag_len, uint8_t **out, int *out_len) {
    if (out == NULL || out_len == NULL) return WALK_ENCODE;
    *out = NULL;
    *out_len = 0;
    Val *root = NULL;
    int used = 0;
    if (bag == NULL || bag_parse(bag, bag_len, &root, &used) != 0 || root == NULL) return WALK_ENCODE;
    vector<Line> lines = lines_of_list(getm(root, "lines"), NULL);
    const vector<Line> *raw = NULL;
    vector<Line> raw_lines;
    if (getb(root, "raw_present")) {
        raw_lines = lines_of_list(getm(root, "raw"), NULL);
        raw = &raw_lines;
    }
    lines = prepare_lines(lines, raw);
    int rc = solve_prepared(lines, venues_of(root), settings_of(root), root, out, out_len);
    val_free(root);
    return rc;
}

extern "C" int walk_place_solve_files(const char *wm_path, const char *track_path, const uint8_t *extra, int extra_len, uint8_t **out, int *out_len) {
    if (wm_path == NULL || out == NULL || out_len == NULL) return WALK_ENCODE;
    *out = NULL;
    *out_len = 0;
    Val *root = NULL;
    int used = 0;
    if (extra != NULL && extra_len > 0) {
        if (bag_parse(extra, extra_len, &root, &used) != 0 || root == NULL) return WALK_ENCODE;
    } else {
        root = vmap();
    }
    vector<Line> lines = lines_for_path(wm_path);
    vector<Line> raw;
    const vector<Line> *raw_ptr = NULL;
    if (track_path != NULL) {
        raw = lines_for_path(track_path);
        raw_ptr = &raw;
    }
    lines = prepare_lines(lines, raw_ptr);
    int rc = solve_prepared(lines, venues_of(root), settings_of(root), root, out, out_len);
    val_free(root);
    return rc;
}

extern "C" int walk_place_solve_live(const char *wm_path, const uint8_t *extra, int extra_len, uint8_t **out, int *out_len) {
    return walk_place_solve_live_fd(wm_path, -1, extra, extra_len, out, out_len);
}

extern "C" int walk_place_solve_live_fd(const char *wm_path, int fd, const uint8_t *extra, int extra_len, uint8_t **out, int *out_len) {
    if ((wm_path == NULL && fd < 0) || out == NULL || out_len == NULL) return WALK_ENCODE;
    *out = NULL;
    *out_len = 0;
    Val *root = NULL;
    int used = 0;
    if (extra != NULL && extra_len > 0) {
        if (bag_parse(extra, extra_len, &root, &used) != 0 || root == NULL) return WALK_ENCODE;
    } else {
        root = vmap();
    }
    string key = wm_path == NULL ? string() : string(wm_path);
    vector<Line> incoming = lines_of_list(getm(root, "lines"), NULL);
    bool open = false;
    vector<Line> delta;
    vector<Line> revived;
    {
        std::lock_guard<std::mutex> lock(g_mu);
        if (!key.empty() && g_open.count(key)) {
            revived = apply_pending_scan_fills(key);
            auto &src = g_lines[key];
            size_t at = 0;
            auto mark = g_live_at.find(key);
            if (mark != g_live_at.end()) at = mark->second;
            if (at > src.size()) at = 0;
            delta.insert(delta.end(), src.begin() + (ptrdiff_t)at, src.end());
            for (const Line &line : incoming) {
                /* Position, GPS, and phone UWB live in the track. Direction is the segment entry. */
                if (track_type(line.type)) delta.push_back(line);
            }
            LiveKeep &live = g_keep[key];
            for (const Line &line : delta) {
                group_append_line(live.groups, live.side, line);
                if (kept_aside(line) || !place_sample(line)) continue;
                auto placed = place_sample(line);
                if (!placed) continue;
                Ref ref{source_run(line), line.level, placed->key};
                string run = source_run(line);
                auto known = live.open_run.find(run);
                if (known == live.open_run.end() || line.seq < known->second.second) {
                    if (known != live.open_run.end()) live.opening.erase(known->second.first);
                    live.open_run[run] = {ref, line.seq};
                    live.opening[ref] = true;
                }
            }
            g_live_at[key] = src.size();
            open = true;
        }
    }
    if (open) {
        LiveKeep &live = g_keep[key];
        std::set<int> fresh_seqs = ints_of(getm(root, "fresh"));
        vector<Line> fresh;
        for (const Line &line : delta) {
            if (fresh_seqs.count(line.seq)) fresh.push_back(line);
        }
        fresh.insert(fresh.end(), revived.begin(), revived.end());
        Touched touched = solve_touched(live.side, venues_of(root), settings_of(root), fresh_seqs, places_of(root, "closed"), places_of(root, "drawn"), &live.groups, &fresh, &live.opening);
        Val *bag = vmap();
        Val *closed = vlist();
        Val *drawn = vlist();
        for (const auto &item : touched.closed) ladd(closed, solved_row(item.first, item.second));
        for (const auto &item : touched.drawn) ladd(drawn, solved_row(item.first, item.second));
        val_put(bag, "closed", closed);
        val_put(bag, "drawn", drawn);
        int rc = bag_out(bag, out, out_len);
        val_free(root);
        return rc;
    }
    vector<Line> lines;
    int got = WALK_IO;
    if (fd >= 0) got = lines_from_fd(fd, &lines);
    if (got != WALK_OK) got = lines_from_path_open(key, &lines);
    if (got != WALK_OK) {
        val_free(root);
        return WALK_IO;
    }
    lines = carried(lines);
    int rc = solve_prepared(lines, venues_of(root), settings_of(root), root, out, out_len);
    val_free(root);
    return rc;
}
