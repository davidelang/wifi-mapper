enum class PointKind { Gps, Survey };

struct WPoint {
    int seq = 0;
    double lx = 0, ly = 0, wx = 0, wy = 0, weight = 1, acc = 1;
    PointKind kind = PointKind::Gps;
};

struct RangeSample {
    int seq = 0;
    double px = 0, py = 0, lx = 0, ly = 0, distance = 0, weight = 1;
    Ref stretch;
    std::optional<string> bssid, address;
};

struct AngleSample {
    int seq = 0;
    double lx = 0, ly = 0, azimuth = 0, elevation = 0, distance = 0;
    D heading;
    Ref stretch;
    string address;
};

struct NodeFit {
    Node node;
    vector<Ref> from;
};

struct Finger {
    std::map<string, int> aps;
    std::map<string, string> ssids;
    vector<int> seqs;
    string device;
};

struct PhoneOff {
    bool ok = false;
    string second;
    double db = 0;
};

static WPoint drifted_point(const WPoint &point, D rate) {
    auto p = undo_drift(point.lx, point.ly, rate);
    WPoint out = point;
    out.lx = p.first;
    out.ly = p.second;
    return out;
}

static std::pair<double, double> weighted_points(double yaw, double scale, const vector<WPoint> &points) {
    double wsum = 0, tx = 0, ty = 0;
    for (const WPoint &point : points) {
        auto turned = sim_apply(0, 0, yaw, scale, point.lx, point.ly);
        tx += point.weight * (point.wx - turned.first);
        ty += point.weight * (point.wy - turned.second);
        wsum += point.weight;
    }
    if (wsum <= 0) return {0, 0};
    return {tx / wsum, ty / wsum};
}

static double point_residual(double tx, double ty, double yaw, double scale, const WPoint &point) {
    auto p = sim_apply(tx, ty, yaw, scale, point.lx, point.ly);
    return std::hypot(p.first - point.wx, p.second - point.wy);
}

static double normalized_point_rms(double tx, double ty, double yaw, double scale, const vector<WPoint> &points) {
    double sum = 0;
    for (const WPoint &point : points) {
        double ratio = point_residual(tx, ty, yaw, scale, point) / std::max(point.acc, 1e-6);
        sum += ratio * ratio;
    }
    return std::sqrt(sum / (double)points.size());
}

static double point_rms(double tx, double ty, double yaw, double scale, const vector<WPoint> &points) {
    double sum = 0;
    for (const WPoint &point : points) {
        double err = point_residual(tx, ty, yaw, scale, point);
        sum += err * err;
    }
    return std::sqrt(sum / (double)points.size());
}

static vector<Reject> keep_residual(const vector<Reject> &base, const vector<Reject> &extra) {
    vector<Reject> out;
    for (const Reject &row : base) {
        if (!row.reason || *row.reason == REJECT_RESIDUAL) out.push_back(row);
    }
    for (const Reject &row : extra) {
        bool have = false;
        for (const Reject &old : out) {
            if (old.seq == row.seq && old.reason == row.reason) have = true;
        }
        if (!have) out.push_back(row);
    }
    return out;
}

static vector<WPoint> gps_points(const Ref &key, const vector<Line> &members, const vector<Line> &lines, const Settings &settings, const Venue &venue) {
    vector<WPoint> out;
    for (const FixObs &fix : collapse_times(gps_observations(members, settings, venue, &key.frame, lines))) {
        WPoint point;
        point.seq = fix.seq;
        point.lx = fix.lx;
        point.ly = fix.ly;
        point.wx = fix.east;
        point.wy = fix.north;
        point.weight = 1.0 / (fix.acc * fix.acc);
        point.acc = fix.acc;
        point.kind = PointKind::Gps;
        out.push_back(point);
    }
    return out;
}

static std::pair<vector<WPoint>, vector<Reject>> survey_points(const Ref &key, const vector<Line> &lines, const std::map<string, Venue> &venues, const Settings &settings) {
    Venue venue = venue_of(venues, key.level);
    vector<WPoint> accepted;
    vector<Reject> rejected;
    for (const Line &line : lines) {
        if (line.type != "mark" || line.level != key.level || source_run(line) != key.run) continue;
        auto local = place_sample(line);
        if (!local || local->key != key.frame) continue;
        SurveyDec decision = survey_decision(line, key, lines, venue, venues, settings);
        if (decision.reject) {
            rejected.push_back(*decision.reject);
            continue;
        }
        const Radio *radio = decision.owns ? &decision.owned : decision.radio;
        if (radio == NULL) continue;
        double accuracy = std::max(radio->radius, 0.5);
        WPoint point;
        point.seq = line.seq;
        point.lx = local->x;
        point.ly = local->y;
        point.wx = radio->x;
        point.wy = radio->y;
        point.weight = 1.0 / (accuracy * accuracy);
        point.acc = accuracy;
        point.kind = PointKind::Survey;
        accepted.push_back(point);
    }
    return {accepted, rejected};
}

struct Refit {
    Place placement;
    bool measured = false;
};

static Refit refit_stretch(const Ref &key, const Groups &groups, const vector<Line> &lines, const std::map<string, Venue> &venues, const Settings &settings, const std::map<Ref, Place> &closed, const Place &base) {
    vector<Line> members;
    auto it = groups.by.find(key);
    if (it != groups.by.end()) members = it->second;
    Venue venue = venue_of(venues, key.level);
    std::set<int> held;
    for (const Reject &row : base.rejected) {
        if (!seq_in(base.seqs, row.seq)) held.insert(row.seq);
    }
    D rate = base.heading_drift;
    auto survey = survey_points(key, lines, venues, settings);
    vector<WPoint> survey_accepted;
    for (const WPoint &point : survey.first) {
        if (!held.count(point.seq)) survey_accepted.push_back(drifted_point(point, rate));
    }
    bool omit_gps = venue.gps.empty() && !survey_accepted.empty();
    vector<WPoint> gps;
    if (!omit_gps) {
        for (const WPoint &point : gps_points(key, members, lines, settings, venue)) {
            if (!held.count(point.seq)) gps.push_back(drifted_point(point, rate));
        }
    }
    if (gps.empty() && survey_accepted.empty()) {
        if (!survey.second.empty()) {
            Place bridged = bridge_or_unplaced(key, members, lines, settings, base.field_ut, base.heading_spread, closed);
            bridged.rejected = keep_residual(base.rejected, survey.second);
            return {bridged, false};
        }
        return {base, false};
    }
    vector<Reject> rejected = keep_residual(base.rejected, survey.second);
    vector<WPoint> active = gps;
    active.insert(active.end(), survey_accepted.begin(), survey_accepted.end());
    double yaw = base.yaw.ok ? base.yaw.v : (compass_yaw(lines, key).ok ? compass_yaw(lines, key).v : 0);
    auto xy = weighted_points(yaw, base.scale, active);
    for (int pass = 0; pass < 8; pass++) {
        const WPoint *worst = NULL;
        double worst_n = -1;
        for (const WPoint &point : active) {
            if (point.kind != PointKind::Gps) continue;
            double n = point_residual(xy.first, xy.second, yaw, base.scale, point) / point.acc;
            if (worst == NULL || n > worst_n) {
                worst_n = n;
                worst = &point;
            }
        }
        if (worst == NULL) break;
        double err = point_residual(xy.first, xy.second, yaw, base.scale, *worst);
        if (err <= settings.outlier * worst->acc) break;
        bool have = false;
        for (const Reject &row : rejected) {
            if (row.seq == worst->seq && !row.reason) have = true;
        }
        if (!have) rejected.push_back(Reject{worst->seq, err, std::nullopt});
        int drop = worst->seq;
        vector<WPoint> next;
        for (const WPoint &point : active) {
            if (point.seq != drop) next.push_back(point);
        }
        active = next;
        if (active.empty()) break;
        xy = weighted_points(yaw, base.scale, active);
    }
    if (active.empty()) {
        Place bridged = bridge_or_unplaced(key, members, lines, settings, base.field_ut, base.heading_spread, closed);
        bridged.rejected = keep_residual(base.rejected, rejected);
        return {bridged, false};
    }
    vector<WPoint> gps_active;
    for (const WPoint &point : active) {
        if (point.kind == PointKind::Gps) gps_active.push_back(point);
    }
    D residual = base.residual;
    if (!gps_active.empty()) residual = D::yes(normalized_point_rms(xy.first, xy.second, yaw, base.scale, gps_active));
    else if (active.size() >= 2) residual = D::yes(point_rms(xy.first, xy.second, yaw, base.scale, active));
    bool measured = false;
    for (const WPoint &point : active) {
        if (point.kind == PointKind::Gps || point.kind == PointKind::Survey) measured = true;
    }
    string into = into_of(base);
    if (omit_gps) into = INTO_VENUE;
    else if (!venue.gps.empty() && (!gps.empty() || !survey.first.empty())) into = INTO_VENUE;
    Place place = base;
    place.tx = xy.first;
    place.ty = xy.second;
    place.residual = residual;
    place.rejected = rejected;
    place.bridge = std::nullopt;
    place.into = into;
    return {place, measured};
}

static bool strong_stretch(const std::map<Ref, Place> &placed, const Ref &key) {
    auto it = placed.find(key);
    if (it == placed.end()) return false;
    return it->second.grade == GRADE_STRONG || it->second.grade == GRADE_SOLID;
}

static std::optional<Placed> trail_at(const vector<Line> &lines, const string &level, int64_t time_us) {
    std::map<string, const Line *> before, after;
    std::map<string, string> frame_of;
    auto consider = [&](const Line &line) {
        if (line.type != "position" || line.level != level) return;
        auto placed = place_sample(line);
        if (!placed) return;
        string bracket = source_run(line) + string(1, '\0') + placed->key;
        frame_of[bracket] = placed->key;
        auto lo = before.find(bracket);
        if (line.mono <= time_us && (lo == before.end() || line.mono >= lo->second->mono)) before[bracket] = &line;
        auto hi = after.find(bracket);
        if (line.mono >= time_us && (hi == after.end() || line.mono <= hi->second->mono)) after[bracket] = &line;
    };
    if (g_extra_groups != NULL) {
        for (const auto &item : g_extra_groups->by) {
            for (const Line &line : item.second) consider(line);
        }
    } else {
        for (const Line &line : lines) consider(line);
    }
    string best;
    int64_t best_span = INT64_MAX;
    bool best_camera = false;
    bool any = false;
    for (const auto &item : before) {
        auto hi = after.find(item.first);
        if (hi == after.end()) continue;
        string frame = frame_of[item.first];
        bool camera = starts_ar(frame);
        int64_t span = hi->second->mono - item.second->mono;
        if (span > SOURCE_MAX_AGE_NS / 1000LL) continue;
        bool better = !any || (camera && !best_camera) || (camera == best_camera && span < best_span);
        if (better) {
            best = item.first;
            best_span = span;
            best_camera = camera;
            any = true;
        }
    }
    if (!any) return std::nullopt;
    const Line *lo = before[best];
    const Line *hi = after[best];
    auto raw_lo = place_sample(*lo);
    auto raw_hi = place_sample(*hi);
    if (!raw_lo || !raw_hi) return std::nullopt;
    double span = (double)(hi->mono - lo->mono);
    double t = span <= 0 ? 0 : clampd((double)(time_us - lo->mono) / span, 0, 1);
    return Placed{raw_lo->x + (raw_hi->x - raw_lo->x) * t, raw_lo->y + (raw_hi->y - raw_lo->y) * t, raw_lo->key};
}

static std::optional<Placed> uwb_local(const Line &line, const vector<Line> &lines) {
    auto own = place_sample(line);
    if (own) return own;
    return trail_at(lines, line.level, line.mono);
}

static std::optional<string> usable_rtt_bssid(const Line &line, const Settings &settings) {
    if (line.type != "rtt" || !line.rtt.ok) return std::nullopt;
    /* "1" is a reloaded range blank that stored a distance, including zero. */
    if (!ieq(line.rtt.status, "success") && line.rtt.status != "1") return std::nullopt;
    if (!line.rtt.dist.ok || !line.rtt.stddev.ok || !line.rtt.successes) return std::nullopt;
    double distance = line.rtt.dist.v;
    double stddev = line.rtt.stddev.v;
    if (!is_finite(distance) || distance <= 0 || distance > settings.rtt_max) return std::nullopt;
    if (!is_finite(stddev) || stddev < 0 || stddev > settings.rtt_std) return std::nullopt;
    if (*line.rtt.successes < settings.rtt_min_succ) return std::nullopt;
    if (!line.has_rtt_bssid) return std::nullopt;
    return line.rtt_bssid;
}

static std::optional<string> usable_uwb_address(const Line &line) {
    if (line.type != "uwb" || !line.uwb_result.ok || !line.uwb_result.dist.ok) return std::nullopt;
    if (!is_finite(line.uwb_result.dist.v) || line.uwb_result.dist.v <= 0) return std::nullopt;
    return line.uwb_result.address;
}

static std::optional<RangeSample> rtt_sample(const Line &line, const vector<Line> &lines, const std::map<Ref, Place> &placed, const Settings &settings) {
    auto bssid = usable_rtt_bssid(line, settings);
    if (!bssid) return std::nullopt;
    auto local = place_sample(line);
    if (!local) return std::nullopt;
    Ref key{source_run(line), line.level, local->key};
    auto it = placed.find(key);
    if (it == placed.end()) return std::nullopt;
    double yaw = it->second.yaw.ok ? it->second.yaw.v : (compass_yaw(lines, key).ok ? compass_yaw(lines, key).v : 0);
    auto world = apply_place(it->second, local->x, local->y, yaw);
    RangeSample sample;
    sample.seq = line.seq;
    sample.px = world.first;
    sample.py = world.second;
    sample.lx = local->x;
    sample.ly = local->y;
    sample.distance = line.rtt.dist.v;
    sample.weight = 1.0 / std::max(line.rtt.stddev.v * line.rtt.stddev.v, 1e-4);
    sample.stretch = key;
    sample.bssid = *bssid;
    return sample;
}

static std::optional<RangeSample> uwb_sample(const Line &line, const vector<Line> &lines, const std::map<Ref, Place> &placed, const Settings &settings) {
    auto address = usable_uwb_address(line);
    if (!address) return std::nullopt;
    auto local = uwb_local(line, lines);
    if (!local) return std::nullopt;
    Ref key{source_run(line), line.level, local->key};
    auto it = placed.find(key);
    if (it == placed.end()) return std::nullopt;
    double yaw = it->second.yaw.ok ? it->second.yaw.v : (compass_yaw(lines, key).ok ? compass_yaw(lines, key).v : 0);
    auto world = apply_place(it->second, local->x, local->y, yaw);
    RangeSample sample;
    sample.seq = line.seq;
    sample.px = world.first;
    sample.py = world.second;
    sample.lx = local->x;
    sample.ly = local->y;
    sample.distance = line.uwb_result.dist.v;
    sample.weight = 1.0 / std::max(settings.uwb_err * settings.uwb_err, 1e-4);
    sample.stretch = key;
    sample.address = *address;
    return sample;
}

static double node_cost(const vector<RangeSample> &obs, double x, double y, double offset) {
    double sum = 0, w = 0;
    for (const RangeSample &row : obs) {
        double err = std::hypot(x - row.px, y - row.py) + offset - row.distance;
        sum += row.weight * err * err;
        w += row.weight;
    }
    if (w <= 0) return 1e300;
    return sum / w;
}

static double node_rms(const vector<RangeSample> &obs, double x, double y, double offset) {
    double sum = 0;
    for (const RangeSample &row : obs) {
        double err = std::hypot(x - row.px, y - row.py) + offset - row.distance;
        sum += err * err;
    }
    return std::sqrt(sum / (double)obs.size());
}

static bool solve_linear3(double m[3][3], double rhs[3]) {
    double a[3][3];
    double b[3];
    for (int i = 0; i < 3; i++) {
        b[i] = rhs[i];
        for (int k = 0; k < 3; k++) a[i][k] = m[i][k];
    }
    for (int col = 0; col < 3; col++) {
        int pivot = col;
        for (int row = col + 1; row < 3; row++) {
            if (std::fabs(a[row][col]) > std::fabs(a[pivot][col])) pivot = row;
        }
        if (std::fabs(a[pivot][col]) < 1e-12) return false;
        if (pivot != col) {
            for (int k = 0; k < 3; k++) std::swap(a[col][k], a[pivot][k]);
            std::swap(b[col], b[pivot]);
        }
        double div = a[col][col];
        for (int k = col; k < 3; k++) a[col][k] /= div;
        b[col] /= div;
        for (int row = 0; row < 3; row++) {
            if (row == col) continue;
            double factor = a[row][col];
            for (int k = col; k < 3; k++) a[row][k] -= factor * a[col][k];
            b[row] -= factor * b[col];
        }
    }
    for (int i = 0; i < 3; i++) rhs[i] = b[i];
    return true;
}

static std::optional<std::array<double, 3>> polish_node(const vector<RangeSample> &obs, double x0, double y0, double b0) {
    double x = x0, y = y0, b = b0;
    for (int iter = 0; iter < 20; iter++) {
        double jt[3][3] = {};
        double rhs[3] = {};
        for (const RangeSample &row : obs) {
            double dx = x - row.px;
            double dy = y - row.py;
            double r = std::max(std::hypot(dx, dy), 1e-3);
            double err = r + b - row.distance;
            double js[3] = {dx / r, dy / r, 1};
            for (int i = 0; i < 3; i++) {
                rhs[i] += row.weight * js[i] * err;
                for (int k = 0; k < 3; k++) jt[i][k] += row.weight * js[i] * js[k];
            }
        }
        double delta[3] = {rhs[0], rhs[1], rhs[2]};
        if (!solve_linear3(jt, delta)) continue;
        if (node_cost(obs, x - delta[0], y - delta[1], b - delta[2]) <= node_cost(obs, x, y, b) + 1e-6) {
            x -= delta[0];
            y -= delta[1];
            b -= delta[2];
        } else {
            x -= delta[0] * 0.5;
            y -= delta[1] * 0.5;
            b -= delta[2] * 0.5;
        }
        if (std::hypot(delta[0], delta[1]) < 1e-3 && std::fabs(delta[2]) < 1e-3) {
            return std::array<double, 3>{x, y, b};
        }
    }
    if (!is_finite(x) || !is_finite(y) || !is_finite(b)) return std::nullopt;
    return std::array<double, 3>{x, y, b};
}

static std::optional<std::array<double, 3>> solve_node_position(const vector<RangeSample> &obs) {
    if (obs.size() < 3) return std::nullopt;
    double min_x = obs[0].px - obs[0].distance, max_x = obs[0].px + obs[0].distance;
    double min_y = obs[0].py - obs[0].distance, max_y = obs[0].py + obs[0].distance;
    for (const RangeSample &row : obs) {
        min_x = std::min(min_x, row.px - row.distance);
        max_x = std::max(max_x, row.px + row.distance);
        min_y = std::min(min_y, row.py - row.distance);
        max_y = std::max(max_y, row.py + row.distance);
    }
    min_x -= 2;
    max_x += 2;
    min_y -= 2;
    max_y += 2;
    double span = std::max(1.0, std::max(max_x - min_x, max_y - min_y));
    double step = clampd(span / 24.0, 0.5, 2.0);
    double best_x = obs[0].px, best_y = obs[0].py, best = 1e300;
    for (double y = min_y; y <= max_y + 1e-9; y += step) {
        for (double x = min_x; x <= max_x + 1e-9; x += step) {
            double cost = node_cost(obs, x, y, 0);
            if (cost < best) {
                best = cost;
                best_x = x;
                best_y = y;
            }
        }
    }
    return polish_node(obs, best_x, best_y, 0);
}

static bool contains_ref(const vector<Ref> &rows, const Ref &key) {
    return std::find(rows.begin(), rows.end(), key) != rows.end();
}

static vector<NodeFit> solve_nodes(const vector<Line> &lines, const std::map<Ref, Place> &placed, const Settings &settings) {
    vector<RangeSample> ranges, uwb;
    for (const Line &line : lines) {
        if (line.type == "rtt") {
            auto sample = rtt_sample(line, lines, placed, settings);
            if (sample && strong_stretch(placed, sample->stretch)) ranges.push_back(*sample);
        } else if (line.type == "uwb") {
            auto sample = uwb_sample(line, lines, placed, settings);
            if (sample && strong_stretch(placed, sample->stretch)) uwb.push_back(*sample);
        }
    }
    vector<NodeFit> out;
    std::map<string, vector<RangeSample>> by_bssid, by_address;
    vector<string> bssid_order, address_order;
    for (const RangeSample &row : ranges) {
        if (!row.bssid) continue;
        if (!by_bssid.count(*row.bssid)) bssid_order.push_back(*row.bssid);
        by_bssid[*row.bssid].push_back(row);
    }
    for (const string &bssid : bssid_order) {
        const vector<RangeSample> &rows = by_bssid[bssid];
        if (rows.size() < 3) continue;
        auto fit = solve_node_position(rows);
        if (!fit) continue;
        NodeFit node;
        node.node.bssid = bssid;
        node.node.x = (*fit)[0];
        node.node.y = (*fit)[1];
        node.node.offset = (*fit)[2];
        for (const RangeSample &row : rows) {
            if (!contains_ref(node.from, row.stretch)) node.from.push_back(row.stretch);
        }
        out.push_back(node);
    }
    for (const RangeSample &row : uwb) {
        if (!row.address) continue;
        if (!by_address.count(*row.address)) address_order.push_back(*row.address);
        by_address[*row.address].push_back(row);
    }
    for (const string &address : address_order) {
        const vector<RangeSample> &rows = by_address[address];
        if ((int)rows.size() < settings.uwb_min) continue;
        auto fit = solve_node_position(rows);
        if (!fit) continue;
        double rms = node_rms(rows, (*fit)[0], (*fit)[1], (*fit)[2]);
        if (rms > settings.uwb_err) continue;
        NodeFit node;
        node.node.address = address;
        node.node.x = (*fit)[0];
        node.node.y = (*fit)[1];
        node.node.offset = (*fit)[2];
        for (const RangeSample &row : rows) {
            if (!contains_ref(node.from, row.stretch)) node.from.push_back(row.stretch);
        }
        out.push_back(node);
    }
    return out;
}

static bool phone_collinear(const vector<RangeSample> &ranges) {
    vector<std::pair<double, double>> pts;
    for (const RangeSample &row : ranges) {
        bool near = false;
        for (const auto &pt : pts) {
            if (std::hypot(pt.first - row.lx, pt.second - row.ly) < 0.05) near = true;
        }
        if (!near) pts.push_back({row.lx, row.ly});
    }
    if (pts.size() < 3) return true;
    double best = 0, ax = pts[0].first, ay = pts[0].second, bx = pts[1].first, by = pts[1].second;
    for (size_t i = 0; i < pts.size(); i++) {
        for (size_t j = i + 1; j < pts.size(); j++) {
            double span = std::hypot(pts[j].first - pts[i].first, pts[j].second - pts[i].second);
            if (span > best) {
                best = span;
                ax = pts[i].first;
                ay = pts[i].second;
                bx = pts[j].first;
                by = pts[j].second;
            }
        }
    }
    if (best < 0.5) return true;
    double dx = bx - ax, dy = by - ay, off = 0;
    for (const auto &point : pts) {
        double dist = std::fabs((point.first - ax) * dy - (point.second - ay) * dx) / best;
        if (dist > off) off = dist;
    }
    return off < 0.5;
}

static bool uwb_node_ready(const vector<Line> &lines, const string &address, const Settings &settings) {
    int count = 0;
    for (const Line &line : lines) {
        if (line.type != "uwb" || !line.uwb_result.ok) continue;
        if (line.uwb_result.address != address || !line.uwb_result.dist.ok) continue;
        if (is_finite(line.uwb_result.dist.v) && line.uwb_result.dist.v > 0) count += 1;
    }
    return count >= settings.uwb_min;
}

static double translation_cost(const vector<RangeSample> &ranges, const std::map<string, Node> &node_at, double tx, double ty, double yaw, double scale) {
    double sum = 0;
    int n = 0;
    for (const RangeSample &row : ranges) {
        string id = row.bssid ? *row.bssid : (row.address ? *row.address : "");
        auto it = node_at.find(id);
        if (it == node_at.end()) continue;
        auto world = sim_apply(tx, ty, yaw, scale, row.lx, row.ly);
        double err = std::hypot(world.first - it->second.x, world.second - it->second.y) + it->second.offset - row.distance;
        sum += err * err;
        n += 1;
    }
    if (n == 0) return 1e300;
    return sum / (double)n;
}

static std::pair<double, double> seed_translation(const vector<RangeSample> &ranges, const std::map<string, Node> &node_at, double yaw, double scale) {
    if (ranges.empty()) return {0, 0};
    double min_x = 1e300, max_x = -1e300, min_y = 1e300, max_y = -1e300;
    for (const RangeSample &row : ranges) {
        string id = row.bssid ? *row.bssid : (row.address ? *row.address : "");
        auto it = node_at.find(id);
        if (it == node_at.end()) continue;
        auto local = sim_apply(0, 0, yaw, scale, row.lx, row.ly);
        min_x = std::min(min_x, it->second.x - local.first - row.distance);
        max_x = std::max(max_x, it->second.x - local.first + row.distance);
        min_y = std::min(min_y, it->second.y - local.second - row.distance);
        max_y = std::max(max_y, it->second.y - local.second + row.distance);
    }
    if (!is_finite(min_x)) return {0, 0};
    double span = std::max(1.0, std::max(max_x - min_x, max_y - min_y));
    double step = clampd(span / 24.0, 0.5, 2.0);
    double best_x = 0, best_y = 0, best = 1e300;
    for (double y = min_y; y <= max_y + 1e-9; y += step) {
        for (double x = min_x; x <= max_x + 1e-9; x += step) {
            double cost = translation_cost(ranges, node_at, x, y, yaw, scale);
            if (cost < best) {
                best = cost;
                best_x = x;
                best_y = y;
            }
        }
    }
    return {best_x, best_y};
}

static double heading_from_angles(const vector<AngleSample> &angles, const std::map<string, Node> &node_at, double tx, double ty, double yaw, double scale) {
    vector<double> values;
    for (const AngleSample &angle : angles) {
        auto it = node_at.find(angle.address);
        if (it == node_at.end()) continue;
        auto world = sim_apply(tx, ty, yaw, scale, angle.lx, angle.ly);
        values.push_back(wrap_pi(std::atan2(it->second.x - world.first, it->second.y - world.second) - angle.azimuth));
    }
    if (values.empty()) return 0;
    return circ_mean(values);
}

static std::pair<double, double> polish_translation(const vector<RangeSample> &ranges, const vector<AngleSample> &angles, const std::map<string, Node> &node_at, double tx0, double ty0, double yaw, double scale, double heading, double angle_weight) {
    double tx = tx0, ty = ty0;
    for (int iter = 0; iter < 20; iter++) {
        double a00 = 0, a01 = 0, a11 = 0, r0 = 0, r1 = 0;
        for (const RangeSample &row : ranges) {
            string id = row.bssid ? *row.bssid : (row.address ? *row.address : "");
            auto it = node_at.find(id);
            if (it == node_at.end()) continue;
            auto world = sim_apply(tx, ty, yaw, scale, row.lx, row.ly);
            double dx = world.first - it->second.x;
            double dy = world.second - it->second.y;
            double r = std::max(std::hypot(dx, dy), 1e-3);
            double err = r + it->second.offset - row.distance;
            double j0 = dx / r, j1 = dy / r, w = row.weight;
            a00 += w * j0 * j0;
            a01 += w * j0 * j1;
            a11 += w * j1 * j1;
            r0 += w * j0 * err;
            r1 += w * j1 * err;
        }
        for (const AngleSample &angle : angles) {
            auto it = node_at.find(angle.address);
            if (it == node_at.end()) continue;
            auto world = sim_apply(tx, ty, yaw, scale, angle.lx, angle.ly);
            double ex = it->second.x - world.first;
            double ny = it->second.y - world.second;
            double r2 = std::max(ex * ex + ny * ny, 1e-4);
            double used = angle.heading.ok ? angle.heading.v : heading;
            double err_rad = wrap_pi(used + angle.azimuth - std::atan2(ex, ny));
            double dist = std::max(angle.distance, 0.5);
            double err = err_rad * dist;
            double j0 = dist * ny / r2;
            double j1 = -dist * ex / r2;
            double w = angle_weight;
            a00 += w * j0 * j0;
            a01 += w * j0 * j1;
            a11 += w * j1 * j1;
            r0 += w * j0 * err;
            r1 += w * j1 * err;
        }
        double det = a00 * a11 - a01 * a01;
        if (std::fabs(det) < 1e-12) continue;
        double dtx = (r0 * a11 - r1 * a01) / det;
        double dty = (a00 * r1 - a01 * r0) / det;
        double next = translation_cost(ranges, node_at, tx - dtx, ty - dty, yaw, scale);
        double now = translation_cost(ranges, node_at, tx, ty, yaw, scale);
        if (next <= now + 1e-6) {
            tx -= dtx;
            ty -= dty;
        } else {
            tx -= dtx * 0.5;
            ty -= dty * 0.5;
        }
        if (std::hypot(dtx, dty) < 1e-3) return {tx, ty};
    }
    return {tx, ty};
}

static double translation_rms(const vector<RangeSample> &ranges, const vector<AngleSample> &angles, const std::map<string, Node> &node_at, double tx, double ty, double yaw, double scale, double heading) {
    double sum = 0;
    int n = 0;
    for (const RangeSample &row : ranges) {
        string id = row.bssid ? *row.bssid : (row.address ? *row.address : "");
        auto it = node_at.find(id);
        if (it == node_at.end()) continue;
        auto world = sim_apply(tx, ty, yaw, scale, row.lx, row.ly);
        double err = std::hypot(world.first - it->second.x, world.second - it->second.y) + it->second.offset - row.distance;
        sum += err * err;
        n += 1;
    }
    for (const AngleSample &angle : angles) {
        auto it = node_at.find(angle.address);
        if (it == node_at.end()) continue;
        auto world = sim_apply(tx, ty, yaw, scale, angle.lx, angle.ly);
        double used = angle.heading.ok ? angle.heading.v : heading;
        double err_rad = wrap_pi(used + angle.azimuth - std::atan2(it->second.x - world.first, it->second.y - world.second));
        double err = err_rad * std::max(angle.distance, 0.5);
        sum += err * err;
        n += 1;
    }
    if (n == 0) return 1e300;
    return std::sqrt(sum / (double)n);
}

static std::array<double, 3> fit_translation(const vector<RangeSample> &ranges, const vector<AngleSample> &angles, const vector<NodeFit> &nodes, double yaw, double scale, bool solve_heading, double angle_weight) {
    std::map<string, Node> node_at;
    for (const NodeFit &node : nodes) {
        if (node.node.bssid) node_at[*node.node.bssid] = node.node;
        if (node.node.address) node_at[*node.node.address] = node.node;
    }
    double heading = 0;
    for (const AngleSample &angle : angles) {
        if (angle.heading.ok) {
            heading = angle.heading.v;
            break;
        }
    }
    auto seed = seed_translation(ranges, node_at, yaw, scale);
    double tx = seed.first, ty = seed.second;
    int rounds = solve_heading ? 8 : 1;
    for (int i = 0; i < rounds; i++) {
        auto polished = polish_translation(ranges, angles, node_at, tx, ty, yaw, scale, heading, angle_weight);
        tx = polished.first;
        ty = polished.second;
        if (solve_heading) heading = heading_from_angles(angles, node_at, tx, ty, yaw, scale);
    }
    double rms = translation_rms(ranges, angles, node_at, tx, ty, yaw, scale, heading);
    return {tx, ty, rms};
}

static Place place_from_ranges(const Ref &key, const vector<Line> &lines, const Place &base, const vector<NodeFit> &nodes, const Settings &settings) {
    if (base.grade != GRADE_WEAK && base.grade != GRADE_UNPLACED) return base;
    if (nodes.empty()) return base;
    std::map<string, NodeFit> by_bssid, by_address;
    for (const NodeFit &node : nodes) {
        if (node.node.bssid) by_bssid[*node.node.bssid] = node;
        if (node.node.address) by_address[*node.node.address] = node;
    }
    vector<RangeSample> ranges;
    vector<AngleSample> angles;
    for (const Line &line : lines) {
        if (source_run(line) != key.run || line.level != key.level) continue;
        if (line.type == "rtt") {
            auto local = place_sample(line);
            if (!local || local->key != key.frame) continue;
            auto bssid = usable_rtt_bssid(line, settings);
            if (!bssid || !by_bssid.count(*bssid)) continue;
            auto undone = undo_drift(local->x, local->y, base.heading_drift);
            RangeSample sample;
            sample.seq = line.seq;
            sample.lx = undone.first;
            sample.ly = undone.second;
            sample.distance = line.rtt.dist.v;
            sample.weight = 1.0 / std::max(line.rtt.stddev.v * line.rtt.stddev.v, 1e-4);
            sample.stretch = key;
            sample.bssid = *bssid;
            ranges.push_back(sample);
        } else if (line.type == "uwb") {
            auto local = uwb_local(line, lines);
            if (!local || local->key != key.frame) continue;
            auto address = usable_uwb_address(line);
            if (!address || !by_address.count(*address)) continue;
            if (!uwb_node_ready(lines, *address, settings)) continue;
            auto undone = undo_drift(local->x, local->y, base.heading_drift);
            RangeSample sample;
            sample.seq = line.seq;
            sample.lx = undone.first;
            sample.ly = undone.second;
            sample.distance = line.uwb_result.dist.v;
            sample.weight = 1.0 / std::max(settings.uwb_err * settings.uwb_err, 1e-4);
            sample.stretch = key;
            sample.address = *address;
            ranges.push_back(sample);
            if (line.uwb_result.el.ok && line.uwb_result.az.ok &&
                std::fabs(line.uwb_result.el.v) <= settings.uwb_off &&
                std::fabs(line.uwb_result.az.v) <= settings.uwb_off) {
                AngleSample angle;
                angle.seq = line.seq;
                angle.lx = undone.first;
                angle.ly = undone.second;
                angle.azimuth = line.uwb_result.az.v * PI / 180.0;
                angle.elevation = line.uwb_result.el.v;
                angle.heading = line.uwb_result.heading;
                angle.distance = line.uwb_result.dist.v;
                angle.stretch = key;
                angle.address = *address;
                angles.push_back(angle);
            }
        }
    }
    if (ranges.empty() && angles.empty()) return base;
    if (!ranges.empty()) {
        vector<string> ids;
        for (const RangeSample &row : ranges) {
            string id = row.bssid ? *row.bssid : (row.address ? *row.address : "");
            if (!id.empty() && std::find(ids.begin(), ids.end(), id) == ids.end()) ids.push_back(id);
        }
        if ((int)ids.size() < 3) {
            if (ids.size() == 1 && phone_collinear(ranges)) {
                Place line = base;
                line.geometry = "line";
                return line;
            }
            if (ids.size() != 1) return base;
        }
    }
    double yaw = base.yaw.ok ? base.yaw.v : (compass_yaw(lines, key).ok ? compass_yaw(lines, key).v : 0);
    vector<string> angled;
    bool heading_known = false;
    for (const AngleSample &angle : angles) {
        if (std::find(angled.begin(), angled.end(), angle.address) == angled.end()) angled.push_back(angle.address);
        if (angle.heading.ok) heading_known = true;
    }
    bool solve_heading = !heading_known && angled.size() >= 2;
    vector<AngleSample> usable;
    for (const AngleSample &angle : angles) {
        if (std::fabs(angle.elevation) > settings.uwb_off) continue;
        if (std::fabs(angle.azimuth * 180.0 / PI) > settings.uwb_off) continue;
        if (angled.size() < 2 && !angle.heading.ok) continue;
        usable.push_back(angle);
    }
    auto fit = fit_translation(ranges, usable, nodes, yaw, base.scale, solve_heading, settings.uwb_angle);
    double rms = fit[2];
    std::set<string> distinct;
    for (const RangeSample &row : ranges) {
        if (row.bssid) distinct.insert(*row.bssid);
        else if (row.address) distinct.insert(*row.address);
    }
    std::optional<string> grade;
    if ((int)distinct.size() >= 3 && rms <= settings.fit_strong) grade = GRADE_STRONG;
    else if (angled.size() >= 2 && usable.size() >= 2 && rms <= settings.fit_strong) grade = GRADE_STRONG;
    else if ((int)distinct.size() < 3 && !ranges.empty() && rms <= settings.fit_weak) grade = GRADE_WEAK;
    if (!grade) return base;
    vector<int> seqs;
    for (const RangeSample &row : ranges) seqs.push_back(row.seq);
    for (const AngleSample &angle : usable) seqs.push_back(angle.seq);
    Place out = base;
    out.grade = *grade;
    out.tx = fit[0];
    out.ty = fit[1];
    out.residual = D::yes(rms);
    out.seqs = uniq_sorted(seqs);
    out.bridge = std::nullopt;
    out.geometry = "ok";
    return out;
}

static Place stamp_nodes(Place placement, const vector<NodeFit> &nodes, const Ref &key) {
    vector<Node> used;
    for (const NodeFit &node : nodes) {
        if (contains_ref(node.from, key)) used.push_back(node.node);
    }
    if (used.empty()) return placement;
    placement.nodes = used;
    return placement;
}

static std::map<string, int> rssi_map(const vector<Line> &lines, const string &device) {
    std::map<string, int> out;
    for (const Line &line : lines) {
        if (line.type != "scan" || line.device != device) continue;
        for (const Obs &obs : line.bssids) {
            auto mac = real_mac(obs.bssid);
            if (!mac) continue;
            auto it = out.find(*mac);
            if (it == out.end() || obs.rssi > it->second) out[*mac] = obs.rssi;
        }
    }
    return out;
}

static PhoneOff rssi_phone_offset(const vector<Line> &lines) {
    vector<string> devices;
    for (const Line &line : lines) {
        if (line.device.empty()) continue;
        if (std::find(devices.begin(), devices.end(), line.device) == devices.end()) devices.push_back(line.device);
    }
    PhoneOff off;
    if (devices.size() < 2) return off;
    auto first = rssi_map(lines, devices[0]);
    auto second = rssi_map(lines, devices[1]);
    vector<double> diffs;
    for (const auto &item : first) {
        auto it = second.find(item.first);
        if (it == second.end()) continue;
        diffs.push_back((double)item.second - (double)it->second);
    }
    if (diffs.empty()) return off;
    std::sort(diffs.begin(), diffs.end());
    size_t mid = diffs.size() / 2;
    off.ok = true;
    off.second = devices[1];
    off.db = diffs.size() % 2 == 1 ? diffs[mid] : (diffs[mid - 1] + diffs[mid]) / 2.0;
    return off;
}

static Finger finger_of(const Ref &key, const vector<Line> &lines) {
    Finger finger;
    for (const Line &line : lines) {
        if (line.type != "scan" || line.level != key.level || source_run(line) != key.run) continue;
        auto local = place_sample(line);
        if (!local || local->key != key.frame) continue;
        bool hit = false;
        for (const Obs &obs : line.bssids) {
            auto mac = real_mac(obs.bssid);
            if (!mac) continue;
            auto it = finger.aps.find(*mac);
            if (it == finger.aps.end() || obs.rssi > it->second) {
                finger.aps[*mac] = obs.rssi;
                if (obs.has_ssid) finger.ssids[*mac] = obs.ssid;
            }
            hit = true;
        }
        if (hit) {
            finger.seqs.push_back(line.seq);
            if (finger.device.empty()) finger.device = line.device;
        }
    }
    return finger;
}

static double adjusted_rssi(int rssi, const string &device, const PhoneOff &offset) {
    if (!offset.ok || device != offset.second) return rssi;
    return rssi + offset.db;
}

static vector<string> rssi_overlap(const Finger &a, const Finger &b, const PhoneOff &offset, const Settings &settings) {
    vector<string> out;
    for (const auto &item : a.aps) {
        auto it = b.aps.find(item.first);
        if (it == b.aps.end()) continue;
        double left = adjusted_rssi(item.second, a.device, offset);
        double right = adjusted_rssi(it->second, b.device, offset);
        if (left < settings.rssi_dbm || right < settings.rssi_dbm) continue;
        if (std::fabs(left - right) > settings.rssi_agree) continue;
        out.push_back(item.first);
    }
    return out;
}

static string overlap_label(const vector<string> &macs, const Finger &mine, const Finger &other, const Ref &other_key) {
    string best_mac = macs.front();
    int best = INT32_MIN;
    for (const string &mac : macs) {
        int left = mine.aps.count(mac) ? mine.aps.at(mac) : INT32_MIN;
        int right = other.aps.count(mac) ? other.aps.at(mac) : INT32_MIN;
        int rssi = std::min(left, right);
        if (rssi > best) {
            best = rssi;
            best_mac = mac;
        }
    }
    if (mine.ssids.count(best_mac)) return mine.ssids.at(best_mac);
    if (other.ssids.count(best_mac)) return other.ssids.at(best_mac);
    return other_key.level;
}

static std::map<Ref, Place> apply_rssi(const vector<Line> &lines, const vector<Ref> &order, const std::map<Ref, Place> &placed, const std::map<Ref, bool> &measured, const PhoneOff &offset, const Settings &settings) {
    std::map<Ref, Finger> prints;
    for (const Ref &key : order) prints[key] = finger_of(key, lines);
    std::map<Ref, Place> out;
    for (const Ref &key : order) {
        Place placement = placed.at(key);
        const Finger &mine = prints.at(key);
        int best_count = 0;
        std::optional<string> best_label;
        vector<int> listed;
        for (const Ref &other_key : order) {
            if (other_key == key || other_key.level != key.level) continue;
            auto other_place = placed.find(other_key);
            if (other_place == placed.end() || other_place->second.grade == GRADE_UNPLACED) continue;
            vector<string> overlap = rssi_overlap(mine, prints.at(other_key), offset, settings);
            if ((int)overlap.size() < settings.rssi_aps) continue;
            auto was = measured.find(key);
            if (was != measured.end() && was->second) listed.insert(listed.end(), mine.seqs.begin(), mine.seqs.end());
            if (placement.grade == GRADE_UNPLACED && (int)overlap.size() > best_count) {
                best_count = (int)overlap.size();
                best_label = overlap_label(overlap, mine, prints.at(other_key), other_key);
            }
        }
        if (!listed.empty()) {
            listed.insert(listed.end(), placement.seqs.begin(), placement.seqs.end());
            placement.seqs = uniq_sorted(listed);
        }
        if (best_label) placement.near = best_label;
        if (offset.ok) placement.rssi_offset = D::yes(offset.db);
        out[key] = placement;
    }
    return out;
}

std::map<Ref, Place> joint_placements(const vector<Line> &lines, const std::map<string, Venue> &venues, const Settings &settings, const vector<Ref> &order, const Groups &groups, const std::map<Ref, Place> &closed, const std::map<Ref, bool> *limit, const std::map<Ref, Place> &drawn) {
    auto frozen = [&](const Ref &key) -> Place {
        auto it = drawn.find(key);
        if (it != drawn.end()) return it->second;
        return closed.at(key);
    };
    std::map<Ref, Refit> refit;
    std::map<Ref, Place> placed;
    for (const Ref &key : order) {
        if (limit != NULL && !limit->count(key)) {
            Place kept = frozen(key);
            refit[key] = {kept, false};
            placed[key] = kept;
            continue;
        }
        Refit fit = refit_stretch(key, groups, lines, venues, settings, closed, closed.at(key));
        refit[key] = fit;
        placed[key] = fit.placement;
    }
    vector<NodeFit> nodes = solve_nodes(lines, placed, settings);
    std::map<Ref, Place> upgraded;
    std::map<Ref, bool> measured;
    for (const Ref &key : order) {
        if (limit != NULL && !limit->count(key)) {
            upgraded[key] = frozen(key);
            measured[key] = false;
            continue;
        }
        const Refit &fit = refit.at(key);
        Place raised = place_from_ranges(key, lines, fit.placement, nodes, settings);
        upgraded[key] = stamp_nodes(raised, nodes, key);
        measured[key] = fit.measured || raised.grade != fit.placement.grade || raised.seqs != fit.placement.seqs;
    }
    PhoneOff offset = rssi_phone_offset(lines);
    std::map<Ref, Place> applied = apply_rssi(lines, order, upgraded, measured, offset, settings);
    if (limit == NULL) return applied;
    std::map<Ref, Place> out;
    for (const Ref &key : order) out[key] = limit->count(key) ? applied.at(key) : frozen(key);
    return out;
}

static std::optional<Ref> direct_stretch(const Line &line, const vector<Line> &lines) {
    auto placed = place_sample(line);
    if (!placed && line.type == "uwb") placed = trail_at(lines, line.level, line.mono);
    if (placed) return Ref{source_run(line), line.level, placed->key};
    if (line.type != "north_align" || !line.north_align.ok) return std::nullopt;
    return Ref{source_run(line), line.level, "ar:" + std::to_string(line.north_align.generation)};
}

static std::pair<std::set<string>, std::set<string>> range_ids(const Ref &key, const vector<Line> &lines, const Settings &settings) {
    std::set<string> bssids, addresses;
    for (const Line &line : lines) {
        if (line.level != key.level || source_run(line) != key.run) continue;
        auto placed = place_sample(line);
        if (!placed && line.type == "uwb") placed = trail_at(lines, line.level, line.mono);
        if (!placed || placed->key != key.frame) continue;
        auto bssid = usable_rtt_bssid(line, settings);
        if (bssid) bssids.insert(*bssid);
        auto address = usable_uwb_address(line);
        if (address) addresses.insert(*address);
    }
    return {bssids, addresses};
}

struct MarkLink {
    string label;
    string mac;
    string uid;
};

static std::optional<MarkLink> mark_link(const Line &line) {
    if (line.type != "mark") return std::nullopt;
    string label = line.has_mark_label ? line.mark_label : "";
    auto mac = real_mac(line.mark_bssid);
    string uid = line.has_nfc_uid ? normalize_uid(line.nfc_uid) : "";
    if (label.empty() && !mac && uid.empty()) return std::nullopt;
    return MarkLink{label, mac ? *mac : "", uid};
}

static bool marks_match(const MarkLink &a, const MarkLink &b) {
    if (!a.label.empty() && a.label == b.label) return true;
    if (!a.mac.empty() && a.mac == b.mac) return true;
    if (!a.uid.empty() && a.uid == b.uid) return true;
    return false;
}

static bool shares_mark(const Ref &key, const std::map<Ref, bool> &dirty, const vector<Line> &fresh, const Groups &groups) {
    vector<MarkLink> mine;
    auto it = groups.by.find(key);
    if (it != groups.by.end()) {
        for (const Line &line : it->second) {
            auto link = mark_link(line);
            if (link) mine.push_back(*link);
        }
    }
    if (mine.empty()) return false;
    for (const Line &line : fresh) {
        auto link = mark_link(line);
        if (!link) continue;
        for (const auto &row : mine) {
            if (marks_match(row, *link)) return true;
        }
    }
    for (const auto &other : dirty) {
        if (other.first.level != key.level) continue;
        auto rows = groups.by.find(other.first);
        if (rows == groups.by.end()) continue;
        for (const Line &line : rows->second) {
            auto link = mark_link(line);
            if (!link) continue;
            for (const auto &row : mine) {
                if (marks_match(row, *link)) return true;
            }
        }
    }
    return false;
}

static bool shares_range(const Ref &key, const std::map<Ref, bool> &dirty, const vector<Line> &fresh, const vector<Line> &lines, const Settings &settings) {
    auto mine = range_ids(key, lines, settings);
    if (mine.first.empty() && mine.second.empty()) return false;
    for (const Line &line : fresh) {
        auto bssid = usable_rtt_bssid(line, settings);
        if (bssid && mine.first.count(*bssid)) return true;
        auto address = usable_uwb_address(line);
        if (address && mine.second.count(*address)) return true;
    }
    for (const auto &other : dirty) {
        if (other.first.level != key.level || other.first.run != key.run) continue;
        auto theirs = range_ids(other.first, lines, settings);
        for (const string &id : mine.first) {
            if (theirs.first.count(id)) return true;
        }
        for (const string &id : mine.second) {
            if (theirs.second.count(id)) return true;
        }
    }
    return false;
}

static bool survey_gate(double x, double y, const Ref &key, const vector<Line> &lines, const Venue &venue, const Settings &settings) {
    D nearest = nearest_walk_fix(x, y, key, lines, venue, settings);
    return !nearest.ok || nearest.v <= settings.venue_max;
}

static bool survey_distance_from_fix(const Ref &key, const vector<Line> &fresh, const vector<Line> &lines, const std::map<string, Venue> &venues, const Settings &settings) {
    std::set<int> skip;
    for (const Line &line : fresh) {
        if (source_run(line) == key.run && good_fix(line, settings)) skip.insert(line.seq);
    }
    if (skip.empty()) return false;
    Venue venue = venue_of(venues, key.level);
    vector<Line> earlier;
    for (const Line &line : lines) {
        if (!skip.count(line.seq)) earlier.push_back(line);
    }
    for (const Line &line : lines) {
        if (line.type != "mark" || line.level != key.level || source_run(line) != key.run) continue;
        auto local = place_sample(line);
        if (!local || local->key != key.frame) continue;
        double x = 0, y = 0;
        const Radio *radio = surveyed(venue, real_mac(line.mark_bssid));
        if (radio != NULL) {
            x = radio->x;
            y = radio->y;
        } else {
            const AnchorPoint *anchor = surveyed_anchor(venue, line);
            if (anchor != NULL) {
                x = anchor->x;
                y = anchor->y;
            } else {
                continue;
            }
        }
        if (std::fabs(x) < 1e-9 && std::fabs(y) < 1e-9) continue;
        if (survey_gate(x, y, key, earlier, venue, settings) != survey_gate(x, y, key, lines, venue, settings)) return true;
    }
    return false;
}

static bool uses_bridge_from(const Ref &key, const std::map<Ref, bool> &dirty, const Groups &groups, const vector<Line> &lines, const std::map<Ref, Place> &known, const Settings &settings) {
    if (!starts_ar(key.frame)) return false;
    auto it = groups.by.find(key);
    if (it == groups.by.end()) return false;
    const vector<Line> &members = it->second;
    if (!earlier_stretch(key, members, lines)) return false;
    const Line *first = NULL;
    for (const Line &line : members) {
        if (line.type == "position" && (first == NULL || line.seq < first->seq)) first = &line;
    }
    if (first == NULL) {
        for (const Line &line : members) {
            if (first == NULL || line.seq < first->seq) first = &line;
        }
    }
    if (first == NULL) return false;
    double drift = first->step_drift.ok ? first->step_drift.v : 0;
    if (drift > settings.step_drift) return false;
    if (!absolute_constraints(key, members, lines, Venue(), settings, {}).empty()) return false;
    auto prev = previous_stretch(key, members, lines, known);
    if (!prev) return false;
    return dirty.count(Ref{key.run, key.level, prev->first.frame}) != 0;
}

static bool unplaced_near_scan(const Ref &key, const std::map<Ref, bool> &dirty, const vector<Line> &lines, const std::map<Ref, Place> &known, const Settings &settings) {
    string grade = GRADE_UNPLACED;
    auto it = known.find(key);
    if (it != known.end()) grade = it->second.grade;
    if (grade != GRADE_UNPLACED) return false;
    Finger mine = finger_of(key, lines);
    if (mine.aps.empty()) return false;
    for (const auto &other : dirty) {
        if (other.first == key || other.first.level != key.level) continue;
        if ((int)rssi_overlap(mine, finger_of(other.first, lines), PhoneOff(), settings).size() >= settings.rssi_aps) return true;
    }
    return false;
}

static bool linked_to(const Ref &key, const std::map<Ref, bool> &dirty, const vector<Line> &fresh, const Groups &groups, const vector<Line> &lines, const std::map<Ref, Place> &known, const std::map<string, Venue> &venues, const Settings &settings) {
    if (shares_mark(key, dirty, fresh, groups)) return true;
    if (shares_range(key, dirty, fresh, lines, settings)) return true;
    if (uses_bridge_from(key, dirty, groups, lines, known, settings)) return true;
    if (unplaced_near_scan(key, dirty, lines, known, settings)) return true;
    if (survey_distance_from_fix(key, fresh, lines, venues, settings)) return true;
    return false;
}

static std::map<Ref, bool> touched_closure(const vector<Line> &lines, const Groups &groups, const vector<Line> &fresh, const std::map<Ref, Place> &known, const std::map<string, Venue> &venues, const Settings &settings) {
    std::map<Ref, bool> dirty;
    for (const Line &line : fresh) {
        auto direct = direct_stretch(line, lines);
        if (direct) dirty[*direct] = true;
        if (!detached_gps_fix(line)) continue;
        string anchored = detached_anchor_frame(line, lines);
        if (anchored != "gps") dirty[Ref{source_run(line), line.level, anchored}] = true;
    }
    bool grew = true;
    while (grew) {
        grew = false;
        for (const Ref &key : groups.inserted) {
            if (dirty.count(key)) continue;
            if (!linked_to(key, dirty, fresh, groups, lines, known, venues, settings)) continue;
            dirty[key] = true;
            grew = true;
        }
    }
    return dirty;
}

Touched solve_touched(const vector<Line> &lines, const std::map<string, Venue> &venues, const Settings &settings, const std::set<int> &fresh_seqs, const std::map<Ref, Place> &closed_known, const std::map<Ref, Place> &drawn_known, const Groups *ready, const vector<Line> *fresh_lines, const std::map<Ref, bool> *ready_opening) {
    Groups owned;
    const Groups *gp = ready;
    if (gp == NULL) {
        owned = group_stretches(lines);
        gp = &owned;
    }
    const Groups &groups = *gp;
    vector<Ref> order = order_groups(groups);
    std::map<Ref, bool> opening = ready_opening != NULL ? *ready_opening : opening_set(lines);
    if (order.empty()) return {closed_known, drawn_known};
    vector<Line> fresh_owned;
    if (fresh_lines == NULL) {
        for (const Line &line : lines) {
            if (fresh_seqs.count(line.seq)) fresh_owned.push_back(line);
        }
        fresh_lines = &fresh_owned;
    }
    const vector<Line> &fresh = *fresh_lines;
    const Groups *saved_groups = g_extra_groups;
    if (ready != NULL) g_extra_groups = ready;
    struct RestoreGroups {
        const Groups *saved;
        bool active;
        ~RestoreGroups() { if (active) g_extra_groups = saved; }
    } restore{saved_groups, ready != NULL};
    std::map<Ref, bool> active = touched_closure(lines, groups, fresh, closed_known, venues, settings);
    for (const Ref &key : order) {
        if (!closed_known.count(key)) active[key] = true;
    }
    std::map<Ref, Place> closed = closed_known;
    for (int round = 0; round < 6 && !active.empty(); round++) {
        std::map<Ref, Place> next = closed;
        for (const Ref &key : order) {
            if (!active.count(key)) continue;
            std::map<Ref, Place> so_far = closed;
            for (const auto &item : next) so_far[item.first] = item.second;
            vector<Constraint> shared = shared_constraints(key, groups, so_far, venues, lines);
            next[key] = solve_one(key, groups.by.at(key), lines, venues, settings, shared, so_far, opening.count(key) != 0);
        }
        bool changed = false;
        for (const auto &item : active) {
            if (next.count(item.first) && placement_changed(closed.count(item.first) ? &closed[item.first] : NULL, next[item.first])) changed = true;
        }
        closed = next;
        if (!changed) break;
        for (const auto &item : touched_closure(lines, groups, fresh, closed, venues, settings)) active[item.first] = true;
        for (const Ref &key : order) {
            if (!closed.count(key)) active[key] = true;
        }
    }
    std::map<Ref, Place> joint = joint_placements(lines, venues, settings, order, groups, closed, &active, drawn_known);
    std::map<Ref, Place> drawn = drawn_known;
    std::map<Ref, Place> closed_out = closed_known;
    for (const auto &item : active) {
        auto it = joint.find(item.first);
        if (it == joint.end()) continue;
        drawn[item.first] = it->second;
        closed_out[item.first] = closed.at(item.first);
    }
    return {closed_out, drawn};
}
