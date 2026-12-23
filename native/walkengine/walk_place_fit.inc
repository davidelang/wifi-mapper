#include <cctype>
#include <cstdio>

static bool starts_ar(const string &frame) { return frame.rfind("ar:", 0) == 0; }

static bool scale_gated_frame(const string &frame) { return starts_ar(frame) || frame == "steps"; }

static bool ieq(const string &a, const char *b) {
    size_t n = std::strlen(b);
    if (a.size() != n) return false;
    for (size_t i = 0; i < n; i++) {
        if (std::tolower((unsigned char)a[i]) != std::tolower((unsigned char)b[i])) return false;
    }
    return true;
}

static bool seq_in(const vector<int> &xs, int seq) { return contains_seq(xs, seq); }

static bool any_seq_in(const vector<int> &xs, const vector<int> &ban) {
    for (int seq : xs) {
        if (seq_in(ban, seq)) return true;
    }
    return false;
}

static vector<int> seqs_or(const Constraint &row) {
    if (!row.seqs.empty()) return row.seqs;
    return {row.seq};
}

struct HullPt {
    double x, y;
    int index;
};

static double hull_cross(const HullPt &o, const HullPt &a, const HullPt &b) {
    return (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x);
}

static vector<HullPt> convex_hull(vector<HullPt> points) {
    std::sort(points.begin(), points.end(), [](const HullPt &a, const HullPt &b) {
        if (a.x != b.x) return a.x < b.x;
        if (a.y != b.y) return a.y < b.y;
        return a.index < b.index;
    });
    if (points.size() <= 2) return points;
    vector<HullPt> lower;
    for (const HullPt &point : points) {
        while (lower.size() >= 2 && hull_cross(lower[lower.size() - 2], lower.back(), point) <= 0) lower.pop_back();
        lower.push_back(point);
    }
    vector<HullPt> upper;
    for (int i = (int)points.size() - 1; i >= 0; i--) {
        const HullPt &point = points[i];
        while (upper.size() >= 2 && hull_cross(upper[upper.size() - 2], upper.back(), point) <= 0) upper.pop_back();
        upper.push_back(point);
    }
    lower.pop_back();
    upper.pop_back();
    lower.insert(lower.end(), upper.begin(), upper.end());
    if (lower.size() >= 2) return lower;
    return points;
}

static std::optional<std::pair<int, int>> farthest_idx(const vector<Constraint> &rows, bool world) {
    if (rows.size() < 2) return std::nullopt;
    vector<HullPt> points;
    for (int i = 0; i < (int)rows.size(); i++) {
        HullPt p;
        p.x = world ? rows[i].wx : rows[i].lx;
        p.y = world ? rows[i].wy : rows[i].ly;
        p.index = i;
        points.push_back(p);
    }
    vector<HullPt> hull = convex_hull(points);
    if (hull.size() < 2) return std::nullopt;
    if (hull.size() == 2) return std::pair<int, int>{hull[0].index, hull[1].index};
    double best_d = -1;
    int best_i = hull[0].index;
    int best_j = hull[1].index;
    int j = 1;
    int n = (int)hull.size();
    int spins = 0;
    for (int i = 0; i < n; i++) {
        const HullPt &next = hull[(i + 1) % n];
        int steps = 0;
        while (steps < n) {
            int jn = (j + 1) % n;
            bool farther = std::fabs(hull_cross(hull[i], next, hull[jn])) > std::fabs(hull_cross(hull[i], next, hull[j]));
            if (!farther) break;
            j = jn;
            steps += 1;
            spins += 1;
            if (spins > n * n) break;
        }
        double d = std::hypot(hull[i].x - hull[j].x, hull[i].y - hull[j].y);
        if (d > best_d) {
            best_d = d;
            best_i = hull[i].index;
            best_j = hull[j].index;
        }
    }
    if (best_i == best_j) return std::nullopt;
    return std::pair<int, int>{best_i, best_j};
}

static double constraint_error(double tx, double ty, double yaw, double scale, const Constraint &row) {
    auto p = sim_apply(tx, ty, yaw, scale, row.lx, row.ly);
    return std::hypot(p.first - row.wx, p.second - row.wy);
}

static double residual_rms(double tx, double ty, double yaw, double scale, const vector<Constraint> &rows) {
    double sum = 0;
    for (const Constraint &row : rows) {
        double err = constraint_error(tx, ty, yaw, scale, row);
        sum += err * err;
    }
    return std::sqrt(sum / (double)rows.size());
}

static double normalized_residual(double tx, double ty, double yaw, double scale, const vector<Constraint> &rows) {
    double sum = 0;
    for (const Constraint &row : rows) {
        double ratio = constraint_error(tx, ty, yaw, scale, row) / std::max(row.acc, 1e-6);
        sum += ratio * ratio;
    }
    return std::sqrt(sum / (double)rows.size());
}

static std::pair<double, double> weighted_translation(double yaw, double scale, const vector<Constraint> &rows) {
    double wsum = 0, tx = 0, ty = 0;
    for (const Constraint &row : rows) {
        double w = 1.0 / std::max(row.acc * row.acc, 1e-6);
        auto turned = sim_apply(0, 0, yaw, scale, row.lx, row.ly);
        tx += w * (row.wx - turned.first);
        ty += w * (row.wy - turned.second);
        wsum += w;
    }
    if (wsum <= 0) return {0, 0};
    return {tx / wsum, ty / wsum};
}

static double farthest_scale(const vector<Constraint> &rows) {
    auto pair = farthest_idx(rows, false);
    if (!pair) return 1;
    const Constraint &a = rows[pair->first];
    const Constraint &b = rows[pair->second];
    double local = std::hypot(b.lx - a.lx, b.ly - a.ly);
    if (local < 1e-9) return 1;
    double world = std::hypot(b.wx - a.wx, b.wy - a.wy);
    return world / local;
}

struct PairModel {
    double yaw, tx, ty;
};

static PairModel pair_model(const Constraint &a, const Constraint &b, double scale) {
    double lx = b.lx - a.lx, ly = b.ly - a.ly, wx = b.wx - a.wx, wy = b.wy - a.wy;
    double yaw = 0;
    if (std::hypot(lx, ly) >= 1e-9 && std::hypot(wx, wy) >= 1e-9) yaw = wrap_pi(std::atan2(wy, wx) - std::atan2(ly, lx));
    auto t = weighted_translation(yaw, scale, {a, b});
    return {yaw, t.first, t.second};
}

static double gps_norm(const PairModel &model, double scale, const Constraint &row) {
    return constraint_error(model.tx, model.ty, model.yaw, scale, row) / std::max(row.acc, 1e-6);
}

static double circ_mean(const vector<double> &yaws) {
    double x = 0, y = 0;
    for (double yaw : yaws) {
        x += std::cos(yaw);
        y += std::sin(yaw);
    }
    return std::atan2(y, x);
}

struct DirChoice {
    D yaw;
    bool rejected = false;
    std::optional<string> reason;
    bool undecided = false;
    bool chosen = false;
};

static bool group_agree(const vector<Reading> &readings, double limit) {
    for (size_t i = 0; i < readings.size(); i++) {
        for (size_t j = i + 1; j < readings.size(); j++) {
            if (ang_diff(readings[i].yaw, readings[j].yaw) > limit) return false;
        }
    }
    return true;
}

static vector<Reading> largest_agreeing(const vector<Reading> &readings, double limit) {
    vector<Reading> best;
    for (const Reading &seed : readings) {
        vector<Reading> group;
        for (const Reading &row : readings) {
            if (ang_diff(row.yaw, seed.yaw) <= limit) group.push_back(row);
        }
        if (!group_agree(group, limit)) continue;
        if (group.size() > best.size()) best = group;
    }
    return best;
}

static vector<Reading> direction_readings(vector<Constraint> rows) {
    std::sort(rows.begin(), rows.end(), [](const Constraint &a, const Constraint &b) {
        if (a.utc != b.utc) return a.utc < b.utc;
        return a.seq < b.seq;
    });
    vector<Reading> out;
    for (size_t i = 0; i + 1 < rows.size(); i++) {
        const Constraint &a = rows[i];
        const Constraint &b = rows[i + 1];
        double lx = b.lx - a.lx, ly = b.ly - a.ly, wx = b.wx - a.wx, wy = b.wy - a.wy;
        double local = std::hypot(lx, ly), world = std::hypot(wx, wy);
        if (local < 0.5 || world < 0.5) continue;
        Reading r;
        r.yaw = wrap_pi(std::atan2(wy, wx) - std::atan2(ly, lx));
        r.quality = world / std::max(std::max(a.acc, b.acc), 0.5);
        r.seqs = a.seqs;
        r.seqs.insert(r.seqs.end(), b.seqs.begin(), b.seqs.end());
        r.seqs = uniq_sorted(r.seqs);
        out.push_back(r);
    }
    return out;
}

static D measured_compass(const vector<Line> &lines, const Ref &key, double *sigma_out) {
    double x = 0;
    double y = 0;
    double wsum = 0;
    for (const Line &line : lines) {
        if (line.type != "scan" || line.level != key.level || source_run(line) != key.run) continue;
        auto placed = place_sample(line);
        if (!placed || placed->key != key.frame) continue;
        if (!line.compass_heading.ok || !line.compass_uncertainty.ok) continue;
        if (!is_finite(line.compass_uncertainty.v) || line.compass_uncertainty.v < 0) continue;
        double sigma = std::max(line.compass_uncertainty.v, 1e-3);
        double w = 1.0 / (sigma * sigma);
        x += w * std::cos(line.compass_heading.v);
        y += w * std::sin(line.compass_heading.v);
        wsum += w;
    }
    if (!(wsum > 0)) return D::no();
    *sigma_out = std::max(1.0 / std::sqrt(wsum), 1e-3);
    return D::yes(std::atan2(y, x));
}

static DirChoice choose_direction(const vector<Reading> &readings, D compass, double compass_q, double compass_sigma, const Settings &settings) {
    double limit = settings.disagree * PI / 180.0;
    DirChoice choice;
    if (!compass.ok) {
        if (readings.empty()) return choice;
        vector<Reading> group = largest_agreeing(readings, limit);
        if (group.size() == readings.size() && !readings.empty() && group_agree(group, limit)) {
            vector<double> yaws;
            for (const Reading &r : group) yaws.push_back(r.yaw);
            choice.yaw = D::yes(circ_mean(yaws));
            choice.chosen = true;
            return choice;
        }
        if (!group_agree(readings, limit)) {
            choice.undecided = true;
            return choice;
        }
        vector<double> yaws;
        for (const Reading &r : readings) yaws.push_back(r.yaw);
        choice.yaw = D::yes(circ_mean(yaws));
        choice.chosen = true;
        return choice;
    }
    // No other direction: the compass stands, and the file omits a yaw that is that compass.
    if (readings.empty()) {
        choice.chosen = true;
        return choice;
    }
    // Weight the compass with every other reading, including ones already inside the disagree limit.
    double sigma = compass_sigma;
    if (!is_finite(sigma) || sigma < 0) sigma = 1.0 / std::max(compass_q, 0.25);
    if (sigma < 1e-3) sigma = 1e-3;
    double x = std::cos(compass.v) / (sigma * sigma);
    double y = std::sin(compass.v) / (sigma * sigma);
    for (const Reading &r : readings) {
        double reading_sigma = 1.0 / std::max(r.quality, 1e-6);
        if (reading_sigma < 1e-3) reading_sigma = 1e-3;
        double w = 1.0 / (reading_sigma * reading_sigma);
        x += w * std::cos(r.yaw);
        y += w * std::sin(r.yaw);
    }
    choice.yaw = D::yes(std::atan2(y, x));
    choice.chosen = true;
    choice.rejected = false;
    return choice;
}

static string combined_grade(const vector<Constraint> &gps_rows, const vector<Constraint> &other_rows, D gps_residual, D other_residual, const DirChoice &choice, const Settings &settings) {
    std::optional<string> gps_grade;
    if (!gps_rows.empty()) {
        auto pair = farthest_idx(gps_rows, true);
        double span = 0;
        bool span_ok = false;
        if (pair) {
            const Constraint &a = gps_rows[pair->first];
            const Constraint &b = gps_rows[pair->second];
            span = std::hypot(b.wx - a.wx, b.wy - a.wy);
            span_ok = span > settings.gps_pair * std::max(a.acc, b.acc);
        }
        double norm = gps_residual.ok ? gps_residual.v : 0;
        string grade = GRADE_WEAK;
        if (gps_rows.size() >= 2 && span_ok && norm <= settings.gps_rms) grade = GRADE_SOLID;
        else if (choice.chosen) grade = GRADE_STRONG;
        if (gps_rows.size() >= 2 && norm > settings.outlier) grade = cap_grade(grade, GRADE_WEAK);
        if (choice.undecided) grade = lower_grade(grade);
        gps_grade = grade;
    }
    std::optional<string> other_grade;
    if (!other_rows.empty()) {
        string grade = GRADE_WEAK;
        if (other_rows.size() >= 2) grade = GRADE_SOLID;
        else if (choice.chosen) grade = GRADE_STRONG;
        if (choice.undecided) grade = lower_grade(grade);
        if (other_rows.size() >= 2 && other_residual.ok && other_residual.v > settings.res_solid) grade = cap_grade(grade, GRADE_STRONG);
        if (other_rows.size() >= 2 && other_residual.ok && other_residual.v > settings.res_strong) grade = cap_grade(grade, GRADE_WEAK);
        other_grade = grade;
    }
    if (gps_grade && other_grade) return grade_rank(*gps_grade) <= grade_rank(*other_grade) ? *gps_grade : *other_grade;
    if (gps_grade) return *gps_grade;
    if (other_grade) return *other_grade;
    return GRADE_WEAK;
}

static vector<int> listed_seqs(const vector<Constraint> &rows) {
    vector<int> seqs;
    for (const Constraint &row : rows) {
        if (!row.gps || row.stop) {
            vector<int> add = seqs_or(row);
            seqs.insert(seqs.end(), add.begin(), add.end());
        }
    }
    vector<Constraint> moving;
    for (const Constraint &row : rows) {
        if (row.gps && !row.stop) moving.push_back(row);
    }
    std::sort(moving.begin(), moving.end(), [](const Constraint &a, const Constraint &b) {
        if (a.utc != b.utc) return a.utc < b.utc;
        return a.seq < b.seq;
    });
    if (!moving.empty()) {
        vector<int> a = seqs_or(moving.front());
        vector<int> b = seqs_or(moving.back());
        seqs.insert(seqs.end(), a.begin(), a.end());
        seqs.insert(seqs.end(), b.begin(), b.end());
    }
    return uniq_sorted(seqs);
}

static std::pair<vector<Constraint>, vector<Reject>> drop_gps_outliers(vector<Constraint> rows, const Ref &key, const Settings &settings) {
    vector<Reject> marked;
    int guard = std::max(1, (int)rows.size());
    for (int pass = 0; pass < guard; pass++) {
        vector<Constraint> gps;
        for (const Constraint &row : rows) {
            if (row.gps) gps.push_back(row);
        }
        if (gps.size() < 2) return {rows, marked};
        auto pair = farthest_idx(gps, false);
        if (!pair) return {rows, marked};
        double solved = (rows.size() >= 2 && key.frame != "gps") ? farthest_scale(rows) : 1;
        double scale = 1;
        if (scale_gated_frame(key.frame) && is_finite(solved) && (solved < settings.ar_min || solved > settings.ar_max)) scale = 1;
        else if (key.frame == "gps") scale = 1;
        else if (is_finite(solved) && solved > 0.05) scale = solved;
        const Constraint &a = gps[pair->first];
        const Constraint &b = gps[pair->second];
        PairModel model = pair_model(a, b, scale);
        int worst_i = 0;
        double worst_n = -1;
        for (int i = 0; i < (int)gps.size(); i++) {
            double n = gps_norm(model, scale, gps[i]);
            if (n > worst_n) {
                worst_n = n;
                worst_i = i;
            }
        }
        const Constraint &worst = gps[worst_i];
        double err = constraint_error(model.tx, model.ty, model.yaw, scale, worst);
        double limit = settings.outlier * std::max(worst.acc, 1e-6);
        if (err <= limit) return {rows, marked};
        bool defining = worst.seq == a.seq;
        if (!defining) {
            for (int seq : worst.seqs) {
                if (seq == a.seq || seq == b.seq) defining = true;
            }
        }
        if (defining) {
            double e1 = constraint_error(model.tx, model.ty, model.yaw, scale, a);
            double e2 = constraint_error(model.tx, model.ty, model.yaw, scale, b);
            if (e1 > settings.outlier * std::max(a.acc, 1e-6) && e2 > settings.outlier * std::max(b.acc, 1e-6)) return {rows, marked};
        }
        vector<int> banned = uniq_sorted(seqs_or(worst));
        for (int seq : banned) {
            bool have = false;
            for (const Reject &row : marked) {
                if (row.seq == seq && !row.reason) have = true;
            }
            if (!have) marked.push_back(Reject{seq, err, std::nullopt});
        }
        vector<Constraint> next;
        for (const Constraint &row : rows) {
            if (seq_in(banned, row.seq) || any_seq_in(row.seqs, banned)) continue;
            next.push_back(row);
        }
        rows = next;
    }
    return {rows, marked};
}

struct StepAlong {
    double x, y, s_before, s_at;
    D heading;
};

static Constraint without_drift(const Constraint &row, double rate) {
    auto p = undo_drift(row.lx, row.ly, D::yes(rate));
    Constraint out = row;
    out.lx = p.first;
    out.ly = p.second;
    return out;
}

static double drift_cost(const vector<Constraint> &rows, double rate);

static D heading_residual_slope(const vector<Line> &members, const vector<Constraint> &constraints) {
    if (constraints.size() < 2) return D::no();
    struct StepRow {
        int seq;
        double x, y;
        D heading;
    };
    vector<StepRow> steps;
    for (const Line &line : members) {
        if (!line.steps.ok) continue;
        StepRow row;
        row.seq = line.seq;
        row.x = line.steps.x;
        row.y = line.steps.y;
        row.heading = line.steps.heading.ok ? line.steps.heading : line.heading;
        steps.push_back(row);
    }
    std::sort(steps.begin(), steps.end(), [](const StepRow &a, const StepRow &b) { return a.seq < b.seq; });
    vector<StepAlong> points;
    double prev_x = 0, prev_y = 0, along = 0;
    for (const StepRow &step : steps) {
        double ds = std::hypot(step.x - prev_x, step.y - prev_y);
        StepAlong point;
        point.x = step.x;
        point.y = step.y;
        point.heading = step.heading;
        point.s_before = along;
        along += ds;
        point.s_at = along;
        points.push_back(point);
        prev_x = step.x;
        prev_y = step.y;
    }
    if (points.size() < 2) return D::no();
    vector<Constraint> ordered = constraints;
    std::sort(ordered.begin(), ordered.end(), [&](const Constraint &a, const Constraint &b) {
        auto sat = [&](const Constraint &row) {
            double best = 1e300;
            double s = 0;
            for (const StepAlong &point : points) {
                double d = std::hypot(point.x - row.lx, point.y - row.ly);
                if (d < best) {
                    best = d;
                    s = point.s_at;
                }
            }
            return s;
        };
        return sat(a) < sat(b);
    });
    vector<double> samples_s, samples_r;
    for (size_t i = 0; i + 1 < ordered.size(); i++) {
        const Constraint &a = ordered[i];
        const Constraint &b = ordered[i + 1];
        double chord = std::hypot(b.lx - a.lx, b.ly - a.ly);
        if (chord < 0.5) continue;
        double hc = std::atan2(b.lx - a.lx, b.ly - a.ly);
        auto nearest = [&](const Constraint &row) {
            const StepAlong *best = &points[0];
            double bd = 1e300;
            for (const StepAlong &point : points) {
                double d = std::hypot(point.x - row.lx, point.y - row.ly);
                if (d < bd) {
                    bd = d;
                    best = &point;
                }
            }
            return best;
        };
        const StepAlong *pa = nearest(a);
        const StepAlong *pb = nearest(b);
        double lo = std::min(pa->s_at, pb->s_at);
        double hi = std::max(pa->s_at, pb->s_at);
        for (const StepAlong &point : points) {
            if (point.s_at < lo - 1e-6 || point.s_at > hi + 1e-6) continue;
            if (!point.heading.ok || !is_finite(point.heading.v)) continue;
            samples_s.push_back(point.s_before);
            samples_r.push_back(wrap_pi(point.heading.v - hc));
        }
    }
    if (samples_s.size() < 2) return D::no();
    double mean_s = 0, mean_r = 0;
    for (size_t i = 0; i < samples_s.size(); i++) {
        mean_s += samples_s[i];
        mean_r += samples_r[i];
    }
    mean_s /= (double)samples_s.size();
    mean_r /= (double)samples_r.size();
    double var_s = 0, cov = 0;
    for (size_t i = 0; i < samples_s.size(); i++) {
        double ds = samples_s[i] - mean_s;
        var_s += ds * ds;
        cov += ds * (samples_r[i] - mean_r);
    }
    if (var_s < 1e-6) return D::no();
    double slope = cov / var_s;
    if (!is_finite(slope) || std::fabs(slope) < 1e-4) return D::no();
    return D::yes(slope);
}

static double drift_cost(const vector<Constraint> &rows, double rate) {
    vector<Constraint> undone;
    if (std::fabs(rate) < 1e-12) undone = rows;
    else {
        for (const Constraint &row : rows) undone.push_back(without_drift(row, rate));
    }
    auto pair = farthest_idx(undone, false);
    double yaw = 0, scale = 1;
    if (pair) {
        const Constraint &a = undone[pair->first];
        const Constraint &b = undone[pair->second];
        double lx = b.lx - a.lx, ly = b.ly - a.ly, wx = b.wx - a.wx, wy = b.wy - a.wy;
        if (std::hypot(lx, ly) >= 1e-9 && std::hypot(wx, wy) >= 1e-9) yaw = wrap_pi(std::atan2(wy, wx) - std::atan2(ly, lx));
        double local = std::hypot(lx, ly);
        scale = local < 1e-9 ? 1 : std::hypot(wx, wy) / local;
    }
    auto t = weighted_translation(yaw, scale, undone);
    return residual_rms(t.first, t.second, yaw, scale, undone);
}

static double least_squares_drift(const vector<Constraint> &rows) {
    double best_rate = 0;
    double best_cost = drift_cost(rows, 0);
    for (double rate = -0.2; rate <= 0.2 + 1e-12; rate += 0.002) {
        double cost = drift_cost(rows, rate);
        if (cost < best_cost) {
            best_cost = cost;
            best_rate = rate;
        }
    }
    double left = best_rate - 0.004;
    double right = best_rate + 0.004;
    for (int i = 0; i < 12; i++) {
        double m1 = left + (right - left) / 3.0;
        double m2 = right - (right - left) / 3.0;
        if (drift_cost(rows, m1) < drift_cost(rows, m2)) right = m2;
        else left = m1;
    }
    return (left + right) / 2.0;
}

static D step_heading_drift(const vector<Line> &members, const vector<Constraint> &constraints) {
    if (constraints.size() < 2) return D::no();
    D slope = heading_residual_slope(members, constraints);
    if (constraints.size() < 3) return slope;
    double fitted = least_squares_drift(constraints);
    if (!is_finite(fitted) || std::fabs(fitted) < 1e-4) return D::no();
    if (drift_cost(constraints, fitted) + 1e-3 < drift_cost(constraints, 0)) return D::yes(fitted);
    return D::no();
}

static bool walk_has_position_trail(const vector<Line> &lines) {
    for (const Line &line : lines) {
        if (line.type == "position") return true;
    }
    return false;
}

static bool earlier_stretch(const Ref &key, const vector<Line> &members, const vector<Line> &lines) {
    if (g_extra_groups != NULL) {
        if (members.empty()) return false;
        int start = members[0].seq;
        auto known = g_extra_groups->first_seq.find(key);
        if (known != g_extra_groups->first_seq.end()) start = known->second;
        for (const Ref &other : g_extra_groups->inserted) {
            if (other.level != key.level || (other.run == key.run && other.frame == key.frame)) continue;
            auto seq = g_extra_groups->first_seq.find(other);
            if (seq != g_extra_groups->first_seq.end() && seq->second < start) return true;
        }
        return false;
    }
    if (members.empty()) return false;
    int start = members[0].seq;
    for (const Line &line : members) start = std::min(start, line.seq);
    const bool has_position = walk_has_position_trail(lines);
    for (const Line &line : lines) {
        if (line.type == "rtt" || line.type == "uwb" || line.type == "uwb_range" || line.type == "ble" || line.type == "breadcrumb") continue;
        if (line.type == "scan" && has_position) continue;
        if (line.level != key.level) continue;
        if (line.seq >= start) continue;
        auto placed = place_sample(line);
        if (!placed) continue;
        if (source_run(line) != key.run || placed->key != key.frame) return true;
    }
    return false;
}

static std::optional<std::pair<Place, const Line *>> previous_stretch(const Ref &key, const vector<Line> &members, const vector<Line> &lines, const std::map<Ref, Place> &known) {
    if (g_extra_groups != NULL) {
        if (members.empty()) return std::nullopt;
        int start = members[0].seq;
        auto fs = g_extra_groups->first_seq.find(key);
        if (fs != g_extra_groups->first_seq.end()) start = fs->second;
        std::map<Ref, const Line *> seen;
        for (const Ref &other : g_extra_groups->inserted) {
            if (other.run != key.run || other.level != key.level || other.frame == key.frame) continue;
            for (const Line &line : g_extra_groups->by.at(other)) {
                if (line.seq >= start) continue;
                auto placed = place_sample(line);
                if (!placed || placed->key == key.frame) continue;
                auto it = seen.find(other);
                if (it == seen.end() || line.seq >= it->second->seq) seen[other] = &line;
            }
        }
        std::optional<std::pair<Place, const Line *>> best;
        for (const auto &item : seen) {
            auto it = known.find(item.first);
            if (it == known.end() || it->second.grade == GRADE_UNPLACED) continue;
            if (!best || item.second->seq > best->second->seq) best = std::pair<Place, const Line *>{it->second, item.second};
        }
        return best;
    }
    if (members.empty()) return std::nullopt;
    int start = members[0].seq;
    for (const Line &line : members) start = std::min(start, line.seq);
    std::map<Ref, const Line *> seen;
    for (const Line &line : lines) {
        if (source_run(line) != key.run || line.level != key.level) continue;
        if (line.seq >= start) continue;
        auto placed = place_sample(line);
        if (!placed || placed->key == key.frame) continue;
        Ref ref{key.run, key.level, placed->key};
        auto it = seen.find(ref);
        if (it == seen.end() || line.seq >= it->second->seq) seen[ref] = &line;
    }
    std::optional<std::pair<Place, const Line *>> best;
    for (const auto &item : seen) {
        auto it = known.find(item.first);
        if (it == known.end() || it->second.grade == GRADE_UNPLACED) continue;
        if (!best || item.second->seq > best->second->seq) best = std::pair<Place, const Line *>{it->second, item.second};
    }
    return best;
}

static Place opening_placement(const Ref &key, const Line &first, const vector<Line> &lines, D field, D spread) {
    double compass = compass_yaw(lines, key).ok ? compass_yaw(lines, key).v : 0;
    auto local = place_sample(first);
    double tx = 0, ty = 0;
    if (local) {
        auto turned = sim_apply(0, 0, compass, 1, local->x, local->y);
        tx = -turned.first;
        ty = -turned.second;
    }
    vector<int> seqs;
    const Line *north = north_align_line(lines, key);
    if (north != NULL) seqs.push_back(north->seq);
    seqs.push_back(first.seq);
    return base_place(key, GRADE_WEAK, tx, ty, 1, uniq_sorted(seqs), D::no(), field, spread, NULL);
}

static Place bridge_or_unplaced(const Ref &key, const vector<Line> &members, const vector<Line> &lines, const Settings &settings, D field, D spread, const std::map<Ref, Place> &known) {
    const Line *first = NULL;
    for (const Line &line : members) {
        if (line.type != "position") continue;
        if (first == NULL || line.seq < first->seq) first = &line;
    }
    if (first == NULL) {
        for (const Line &line : members) {
            if (first == NULL || line.seq < first->seq) first = &line;
        }
    }
    if (first == NULL) return base_place(key, GRADE_UNPLACED, 0, 0, 1, {}, D::no(), field, spread, NULL);
    if (!earlier_stretch(key, members, lines)) return opening_placement(key, *first, lines, field, spread);
    double drift = first->step_drift.ok ? first->step_drift.v : 0;
    if (drift > settings.step_drift) return base_place(key, GRADE_UNPLACED, 0, 0, 1, {}, D::no(), field, spread, NULL);
    auto prev = previous_stretch(key, members, lines, known);
    if (!prev) return base_place(key, GRADE_UNPLACED, 0, 0, 1, {}, D::no(), field, spread, NULL);
    const Place &placement = prev->first;
    const Line *end = prev->second;
    auto end_placed = place_sample(*end);
    if (!end_placed) return base_place(key, GRADE_UNPLACED, 0, 0, 1, {}, D::no(), field, spread, NULL);
    double yaw = 0;
    if (placement.yaw.ok) yaw = placement.yaw.v;
    else {
        D c = compass_yaw(lines, Ref{key.run, key.level, placement.frame});
        if (c.ok) yaw = c.v;
    }
    auto end_xy = apply_place(placement, end_placed->x, end_placed->y, yaw);
    double dx = 0, dy = 0;
    if (first->steps.ok && end->steps.ok) {
        dx = first->steps.x - end->steps.x;
        dy = first->steps.y - end->steps.y;
    }
    auto local = place_sample(*first);
    Placed local_p = local ? *local : *end_placed;
    double dest_x = end_xy.first + dx;
    double dest_y = end_xy.second + dy;
    double compass = compass_yaw(lines, key).ok ? compass_yaw(lines, key).v : 0;
    auto turned = sim_apply(0, 0, compass, 1, local_p.x, local_p.y);
    Place out = base_place(key, GRADE_WEAK, dest_x - turned.first, dest_y - turned.second, 1, uniq_sorted({end->seq, first->seq}), D::no(), field, spread, NULL);
    out.bridge = true;
    out.into = placement.into ? *placement.into : string(INTO_WALK);
    return out;
}

static const Obs *beacon_obs(const vector<Line> &lines, const Line &mark) {
    auto mac = real_mac(mark.mark_bssid);
    if (!mac) return NULL;
    int best_seq = INT32_MIN;
    const Obs *best = NULL;
    for (const Line &line : lines) {
        if (line.type != "scan" || line.level != mark.level || source_run(line) != source_run(mark)) continue;
        if (line.seq > mark.seq || line.seq < best_seq) continue;
        const Obs *row = NULL;
        for (const Obs &obs : line.bssids) {
            auto id = real_mac(obs.bssid);
            if (!id || *id != *mac) continue;
            if (!obs.beacon_x.ok && !obs.beacon_y.ok && !obs.has_beacon_reason) continue;
            row = &obs;
        }
        if (row != NULL) {
            best = row;
            best_seq = line.seq;
        }
    }
    return best;
}

static std::optional<Radio> beacon_anchor(const vector<Line> &lines, const Line &mark) {
    const Obs *chosen = beacon_obs(lines, mark);
    if (chosen == NULL || chosen->has_beacon_reason) return std::nullopt;
    if (!chosen->beacon_x.ok || !chosen->beacon_y.ok) return std::nullopt;
    if (!is_finite(chosen->beacon_x.v) || !is_finite(chosen->beacon_y.v)) return std::nullopt;
    auto mac = real_mac(mark.mark_bssid);
    if (!mac) return std::nullopt;
    Radio radio;
    radio.bssid = *mac;
    radio.members = {*mac};
    radio.x = chosen->beacon_x.v;
    radio.y = chosen->beacon_y.v;
    radio.radius = 0.5;
    radio.estimate = false;
    radio.placed = true;
    return radio;
}

static D nearest_walk_fix(double x, double y, const Ref &key, const vector<Line> &lines, const Venue &venue, const Settings &settings) {
    double best = 1e300;
    bool any = false;
    auto consider = [&](const Line &line) {
        if (source_run(line) != key.run || line.level != key.level) return;
        if (!line.gps.ok || !line.gps.acc.ok) return;
        double acc = line.gps.acc.v;
        if (!is_finite(acc) || acc < 0 || acc > settings.gps_anchor) return;
        if (!is_finite(line.gps.lat) || !is_finite(line.gps.lon)) return;
        auto world = venue_tie(line.gps.lat, line.gps.lon, venue.gps);
        if (!world) return;
        double distance = std::hypot(world->first - x, world->second - y);
        any = true;
        if (distance < best) best = distance;
    };
    for (const Line &line : lines) consider(line);
    if (g_extra_groups != NULL) {
        for (const auto &item : g_extra_groups->by) {
            for (const Line &line : item.second) consider(line);
        }
    }
    if (!any) return D::no();
    return D::yes(best);
}

static const Radio *other_level_radio(const Ref &key, const string &bssid, const std::map<string, Venue> &venues) {
    for (const auto &item : venues) {
        if (item.first == key.level) continue;
        const Radio *radio = surveyed(item.second, real_mac(bssid));
        if (radio != NULL) return radio;
    }
    return NULL;
}

struct SurveyDec {
    const Radio *radio = NULL;
    Radio owned;
    bool owns = false;
    std::optional<Reject> reject;
};

static SurveyDec survey_decision(const Line &line, const Ref &key, const vector<Line> &lines, const Venue &venue, const std::map<string, Venue> &venues, const Settings &settings) {
    SurveyDec out;
    const Radio *radio = surveyed(venue, real_mac(line.mark_bssid));
    if (radio == NULL) {
        auto beacon = beacon_anchor(lines, line);
        if (beacon) {
            out.owned = *beacon;
            out.owns = true;
            if (!venue.gps.empty()) {
                D nearest = nearest_walk_fix(out.owned.x, out.owned.y, key, lines, venue, settings);
                if (nearest.ok && nearest.v > settings.venue_max) {
                    out.owns = false;
                    out.reject = Reject{line.seq, nearest.v, string(REJECT_FAR)};
                }
            }
            return out;
        }
        const AnchorPoint *anchor = surveyed_anchor(venue, line);
        if (anchor != NULL) {
            if (std::fabs(anchor->x) < 1e-9 && std::fabs(anchor->y) < 1e-9) {
                out.reject = Reject{line.seq, 0, string(REJECT_ZERO)};
                return out;
            }
            if (!venue.gps.empty()) {
                D nearest = nearest_walk_fix(anchor->x, anchor->y, key, lines, venue, settings);
                if (nearest.ok && nearest.v > settings.venue_max) {
                    out.reject = Reject{line.seq, nearest.v, string(REJECT_FAR)};
                    return out;
                }
            }
            out.owned = Radio{"", {}, anchor->x, anchor->y, std::max(anchor->radius, 0.5), false, true};
            out.owns = true;
            return out;
        }
        const AnchorPoint *other_anc = other_floor_anchor(venue, key, line, venues);
        if (other_anc != NULL) {
            out.reject = Reject{line.seq, std::hypot(other_anc->x, other_anc->y), string(REJECT_FLOOR)};
            return out;
        }
        const Radio *other = other_level_radio(key, line.mark_bssid, venues);
        if (other == NULL) return out;
        out.reject = Reject{line.seq, std::hypot(other->x, other->y), string(REJECT_FLOOR)};
        return out;
    }
    if (std::fabs(radio->x) < 1e-9 && std::fabs(radio->y) < 1e-9) {
        out.reject = Reject{line.seq, 0, string(REJECT_ZERO)};
        return out;
    }
    if (venue.gps.empty()) {
        out.radio = radio;
        return out;
    }
    D nearest = nearest_walk_fix(radio->x, radio->y, key, lines, venue, settings);
    if (nearest.ok && nearest.v > settings.venue_max) {
        out.reject = Reject{line.seq, nearest.v, string(REJECT_FAR)};
        return out;
    }
    out.radio = radio;
    return out;
}

static vector<Constraint> absolute_constraints(const Ref &key, const vector<Line> &members, const vector<Line> &lines, const Venue &venue, const Settings &settings, const std::map<string, Venue> &venues) {
    vector<FixObs> fixes = collapse_times(gps_observations(members, settings, venue, &key.frame, lines));
    vector<Constraint> gps = assemble_gps(fixes, members, settings);
    bool tied = !venue.gps.empty();
    vector<Constraint> survey;
    for (const Line &line : members) {
        if (line.type != "mark" || line.level != key.level || source_run(line) != key.run) continue;
        auto local = place_sample(line);
        if (!local || local->key != key.frame) continue;
        SurveyDec decision = survey_decision(line, key, lines, venue, venues, settings);
        const Radio *radio = decision.owns ? &decision.owned : decision.radio;
        if (radio == NULL) continue;
        Constraint row;
        row.seq = line.seq;
        row.seqs = {line.seq};
        row.lx = local->x;
        row.ly = local->y;
        row.wx = radio->x;
        row.wy = radio->y;
        row.acc = std::max(radio->radius, 0.5);
        row.into_venue = true;
        row.utc = line.utc;
        survey.push_back(row);
    }
    vector<Constraint> out;
    bool omit_gps = !tied && !survey.empty();
    if (!omit_gps) {
        if (tied) {
            for (Constraint row : gps) {
                row.into_venue = true;
                out.push_back(row);
            }
        } else {
            out.insert(out.end(), gps.begin(), gps.end());
        }
    }
    out.insert(out.end(), survey.begin(), survey.end());
    return out;
}

static Place fit_constraints(const Ref &key, const vector<Line> &members, const vector<Line> &lines, const Settings &settings, D field, D spread, const vector<Constraint> &constraints, const string &into, bool opening) {
    D compass = compass_yaw(lines, key);
    double compass_q = compass_quality(field, north_align_spread(lines, key, spread), north_align_accuracy(lines, key), settings.field_min, settings.field_max);
    std::function<Place(const vector<Constraint> &, const vector<Reject> &, bool)> closed_fit;
    closed_fit = [&](const vector<Constraint> &rows, const vector<Reject> &rejected, bool allow_exclude) -> Place {
        D drift = D::no();
        if (key.frame == "steps" && rows.size() >= 2) drift = step_heading_drift(members, rows);
        vector<Constraint> fit_rows = rows;
        if (drift.ok) {
            fit_rows.clear();
            for (const Constraint &row : rows) fit_rows.push_back(without_drift(row, drift.v));
        }
        auto dropped_pair = drop_gps_outliers(fit_rows, key, settings);
        const vector<Constraint> &kept = dropped_pair.first;
        vector<Reject> dropped = dropped_pair.second;
        double measured_sigma = 0;
        D measured = measured_compass(lines, key, &measured_sigma);
        D compass_now = measured.ok ? measured : compass;
        double compass_sigma = measured.ok ? measured_sigma : 1.0 / std::max(compass_q, 0.25);
        if (compass_sigma < 1e-3) compass_sigma = 1e-3;
        DirChoice choice = choose_direction(direction_readings(kept), compass_now, compass_q, compass_sigma, settings);
        bool undirected = starts_ar(key.frame) && kept.size() < 2 && !choice.chosen;
        if (kept.empty() || (undirected && !opening)) {
            Place un = base_place(key, GRADE_UNPLACED, 0, 0, 1, {}, D::no(), field, spread, NULL);
            un.rejected = rejected;
            un.rejected.insert(un.rejected.end(), dropped.begin(), dropped.end());
            return un;
        }
        double geometry_yaw = choice.yaw.ok ? choice.yaw.v : (compass_now.ok ? compass_now.v : 0);
        double solved_scale = (kept.size() >= 2 && key.frame != "gps") ? farthest_scale(kept) : 1;
        D rejected_scale = D::no();
        if (scale_gated_frame(key.frame) && is_finite(solved_scale) && (solved_scale < settings.ar_min || solved_scale > settings.ar_max)) {
            rejected_scale = D::yes(solved_scale);
        }
        double scale = 1;
        if (rejected_scale.ok) scale = 1;
        else if (key.frame == "gps") scale = 1;
        else if (is_finite(solved_scale) && solved_scale > 0.05) scale = solved_scale;
        auto xy = weighted_translation(geometry_yaw, scale, kept);
        vector<Constraint> gps_rows, other_rows;
        for (const Constraint &row : kept) {
            if (row.gps) gps_rows.push_back(row);
            else other_rows.push_back(row);
        }
        D gps_residual = D::no();
        D other_residual = D::no();
        if (!gps_rows.empty()) gps_residual = D::yes(normalized_residual(xy.first, xy.second, geometry_yaw, scale, gps_rows));
        if (other_rows.size() >= 2) other_residual = D::yes(residual_rms(xy.first, xy.second, geometry_yaw, scale, other_rows));
        const Constraint *worst_other = NULL;
        double worst_err = -1;
        for (const Constraint &row : other_rows) {
            double err = constraint_error(xy.first, xy.second, geometry_yaw, scale, row);
            if (worst_other == NULL || err > worst_err) {
                worst_err = err;
                worst_other = &row;
            }
        }
        if (allow_exclude && other_residual.ok && other_residual.v > settings.res_weak && worst_other != NULL) {
            vector<int> banned = worst_other->seqs.empty() ? vector<int>{worst_other->seq} : worst_other->seqs;
            vector<Constraint> rest;
            for (const Constraint &row : rows) {
                if (row.seq == worst_other->seq || any_seq_in(row.seqs, banned)) continue;
                rest.push_back(row);
            }
            vector<Reject> more = rejected;
            more.insert(more.end(), dropped.begin(), dropped.end());
            vector<int> seqs = uniq_sorted(banned);
            for (int seq : seqs) more.push_back(Reject{seq, worst_err, string(REJECT_RESIDUAL)});
            return closed_fit(rest, more, false);
        }
        string grade = combined_grade(gps_rows, other_rows, gps_residual, other_residual, choice, settings);
        if (choice.rejected || rejected_scale.ok) grade = cap_grade(grade, GRADE_STRONG);
        vector<Reject> marked = rejected;
        marked.insert(marked.end(), dropped.begin(), dropped.end());
        if (other_residual.ok && other_residual.v > settings.res_solid && worst_other != NULL) {
            bool have = false;
            for (const Reject &row : marked) {
                if (row.seq == worst_other->seq && row.reason && *row.reason == REJECT_RESIDUAL) have = true;
            }
            if (!have) marked.push_back(Reject{worst_other->seq, worst_err, string(REJECT_RESIDUAL)});
        }
        const StopStats *stop = NULL;
        const Constraint *stop_row = NULL;
        for (const Constraint &row : kept) {
            if (!row.stop) continue;
            if (stop == NULL || row.stop->fix_count > stop->fix_count) {
                stop = &*row.stop;
                stop_row = &row;
            }
        }
        int moving = 0;
        for (const Constraint &row : kept) {
            if (row.gps && !row.stop) moving += 1;
        }
        D stored_yaw = choice.yaw;
        if (stored_yaw.ok && compass.ok && ang_diff(stored_yaw.v, compass.v) <= 1e-6) stored_yaw = D::no();
        Place place = base_place(key, grade, xy.first, xy.second, scale, listed_seqs(kept), stored_yaw, field, spread, stop);
        place.residual = gps_residual.ok ? gps_residual : other_residual;
        place.rejected_scale = rejected_scale;
        if (choice.rejected) place.compass_rejected = true;
        place.reject_reason = choice.reason;
        place.rejected = marked;
        place.into = into;
        if (kept.size() >= 2 && drift.ok) place.heading_drift = drift;
        if (moving > 0) place.moving_count = moving;
        if (stop_row != NULL) place.vertical = stop_row->vertical;
        if (stop != NULL) {
            place.stop_n_eff = D::yes(stop->n_eff);
            place.stop_rho = D::yes(stop->rho);
            place.stop_source = stop->source;
        }
        return place;
    };
    return closed_fit(constraints, {}, true);
}

Place solve_one(const Ref &key, const vector<Line> &members, const vector<Line> &lines, const std::map<string, Venue> &venues, const Settings &settings, const vector<Constraint> &shared, const std::map<Ref, Place> &known, bool opening) {
    Venue venue = venue_of(venues, key.level);
    vector<double> headings;
    for (const Line &line : members) {
        if (line.heading.ok) headings.push_back(line.heading.v);
    }
    D spread = heading_spread(headings);
    D field = north_align_field(lines, key);
    vector<Constraint> absolute = absolute_constraints(key, members, lines, venue, settings, venues);
    vector<int> used;
    for (const Constraint &row : absolute) used.insert(used.end(), row.seqs.begin(), row.seqs.end());
    vector<Constraint> constraints = absolute;
    for (const Constraint &row : shared) {
        if (!seq_in(used, row.seq)) constraints.push_back(row);
    }
    if (!constraints.empty()) {
        bool venue_into = false;
        for (const Constraint &row : constraints) {
            if (row.into_venue) venue_into = true;
        }
        return fit_constraints(key, members, lines, settings, field, spread, constraints, venue_into ? INTO_VENUE : INTO_WALK, opening);
    }
    if (starts_ar(key.frame)) return bridge_or_unplaced(key, members, lines, settings, field, spread, known);
    return base_place(key, GRADE_WEAK, 0, 0, 1, {}, D::no(), field, spread, NULL);
}

static std::optional<std::pair<Place, std::pair<double, double>>> linked_placement(const Ref &key, const string *label, const string *mac, const string *uid, const Groups &groups, const std::map<Ref, Place> &known, const vector<Line> &lines) {
    for (const Ref &other : groups.inserted) {
        if (other == key || other.level != key.level) continue;
        auto it = known.find(other);
        if (it == known.end()) continue;
        if (it->second.grade != GRADE_STRONG && it->second.grade != GRADE_SOLID) continue;
        auto rows = groups.by.find(other);
        if (rows == groups.by.end()) continue;
        for (const Line &row : rows->second) {
            if (row.type != "mark") continue;
            bool label_ok = label != NULL && row.has_mark_label && row.mark_label == *label;
            auto row_mac = real_mac(row.mark_bssid);
            bool mac_ok = mac != NULL && row_mac && *row_mac == *mac;
            bool uid_ok = uid != NULL && row.has_nfc_uid && normalize_uid(row.nfc_uid) == *uid;
            if (!label_ok && !mac_ok && !uid_ok) continue;
            auto local = place_sample(row);
            if (!local) continue;
            double yaw = 0;
            if (it->second.yaw.ok) yaw = it->second.yaw.v;
            else {
                D c = compass_yaw(lines, other);
                if (c.ok) yaw = c.v;
            }
            return std::pair<Place, std::pair<double, double>>{it->second, apply_place(it->second, local->x, local->y, yaw)};
        }
    }
    return std::nullopt;
}

vector<Constraint> shared_constraints(const Ref &key, const Groups &groups, const std::map<Ref, Place> &known, const std::map<string, Venue> &venues, const vector<Line> &lines) {
    Venue venue = venue_of(venues, key.level);
    vector<Constraint> out;
    auto it = groups.by.find(key);
    if (it == groups.by.end()) return out;
    for (const Line &mark : it->second) {
        if (mark.type != "mark") continue;
        auto local = place_sample(mark);
        if (!local || local->key != key.frame) continue;
        if (mark.has_mark_label && !mark.mark_label.empty()) {
            auto linked = linked_placement(key, &mark.mark_label, NULL, NULL, groups, known, lines);
            if (linked) {
                Constraint row;
                row.seq = mark.seq;
                row.seqs = {mark.seq};
                row.lx = local->x;
                row.ly = local->y;
                row.wx = linked->second.first;
                row.wy = linked->second.second;
                row.acc = 1;
                row.into_venue = linked->first.into && *linked->first.into == INTO_VENUE;
                row.utc = mark.utc;
                out.push_back(row);
                continue;
            }
        }
        if (mark.has_nfc_uid && !mark.nfc_uid.empty()) {
            string norm = normalize_uid(mark.nfc_uid);
            if (!norm.empty()) {
                auto linked = linked_placement(key, NULL, NULL, &norm, groups, known, lines);
                if (linked) {
                    Constraint row;
                    row.seq = mark.seq;
                    row.seqs = {mark.seq};
                    row.lx = local->x;
                    row.ly = local->y;
                    row.wx = linked->second.first;
                    row.wy = linked->second.second;
                    row.acc = 1;
                    row.into_venue = linked->first.into && *linked->first.into == INTO_VENUE;
                    row.utc = mark.utc;
                    out.push_back(row);
                    continue;
                }
            }
        }
        auto mac = real_mac(mark.mark_bssid);
        if (!mac || surveyed(venue, mac) == NULL) continue;
        auto linked = linked_placement(key, NULL, &*mac, NULL, groups, known, lines);
        if (!linked) continue;
        Constraint row;
        row.seq = mark.seq;
        row.seqs = {mark.seq};
        row.lx = local->x;
        row.ly = local->y;
        row.wx = linked->second.first;
        row.wy = linked->second.second;
        row.acc = 1;
        row.into_venue = linked->first.into && *linked->first.into == INTO_VENUE;
        row.utc = mark.utc;
        out.push_back(row);
    }
    return out;
}

static void note_group_seq(Groups &groups, const Ref &key, int seq) {
    auto it = groups.first_seq.find(key);
    if (it == groups.first_seq.end() || seq < it->second) groups.first_seq[key] = seq;
}

static bool kept_aside(const Line &line) {
    return line.type == "rtt" || line.type == "uwb" || line.type == "uwb_range" || line.type == "ble" || line.type == "scan" ||
        line.type == "breadcrumb";
}

static void group_append_line(Groups &groups, vector<Line> &side, const Line &line, bool scan_as_sample = false) {
    if (kept_aside(line) && !(scan_as_sample && line.type == "scan")) {
        side.push_back(line);
        return;
    }
    auto placed = place_sample(line);
    if (!placed) {
        side.push_back(line);
        return;
    }
    Ref key{source_run(line), line.level, placed->key};
    if (!groups.by.count(key)) groups.inserted.push_back(key);
    groups.by[key].push_back(line);
    note_group_seq(groups, key, line.seq);
}

Groups group_stretches(const vector<Line> &lines) {
    Groups groups;
    vector<Line> ignored;
    const bool scan_as_sample = !walk_has_position_trail(lines);
    for (const Line &line : lines) {
        if (scan_as_sample) {
            if (line.type == "scan") {
                if (!place_sample(line)) continue;
                group_append_line(groups, ignored, line, true);
            } else if (!kept_aside(line)) {
                if (!place_sample(line)) continue;
                group_append_line(groups, ignored, line, true);
            }
            continue;
        }
        if (kept_aside(line) || !place_sample(line)) continue;
        group_append_line(groups, ignored, line, false);
    }
    return groups;
}

vector<Ref> order_groups(const Groups &groups) {
    vector<Ref> order = groups.inserted;
    std::stable_sort(order.begin(), order.end(), [&](const Ref &a, const Ref &b) {
        auto sa = groups.first_seq.find(a);
        auto sb = groups.first_seq.find(b);
        if (sa != groups.first_seq.end() && sb != groups.first_seq.end()) return sa->second < sb->second;
        int aseq = groups.by.at(a)[0].seq;
        int bseq = groups.by.at(b)[0].seq;
        if (sa == groups.first_seq.end()) {
            for (const Line &line : groups.by.at(a)) aseq = std::min(aseq, line.seq);
        } else {
            aseq = sa->second;
        }
        if (sb == groups.first_seq.end()) {
            for (const Line &line : groups.by.at(b)) bseq = std::min(bseq, line.seq);
        } else {
            bseq = sb->second;
        }
        return aseq < bseq;
    });
    return order;
}

std::map<Ref, bool> opening_set(const vector<Line> &lines) {
    const bool has_position = walk_has_position_trail(lines);
    std::map<string, int> best_seq;
    std::map<string, Ref> best;
    for (const Line &line : lines) {
        if (line.type == "rtt" || line.type == "uwb" || line.type == "uwb_range" || line.type == "ble" || line.type == "placement") continue;
        if (line.type == "scan" && has_position) continue;
        auto placed = place_sample(line);
        if (!placed) continue;
        string run = source_run(line);
        auto it = best_seq.find(run);
        if (it != best_seq.end() && line.seq >= it->second) continue;
        best_seq[run] = line.seq;
        best[run] = Ref{run, line.level, placed->key};
    }
    std::map<Ref, bool> out;
    for (const auto &item : best) out[item.second] = true;
    return out;
}

static bool opt_changed_d(D a, D b, double tol) {
    if (!a.ok || !b.ok) return a.ok != b.ok;
    return std::fabs(a.v - b.v) > tol;
}

static bool yaw_changed(D a, D b) {
    if (!a.ok || !b.ok) return a.ok != b.ok;
    return ang_diff(a.v, b.v) > 1e-3;
}

static bool same_rejects(const vector<Reject> &a, const vector<Reject> &b) {
    if (a.size() != b.size()) return false;
    for (size_t i = 0; i < a.size(); i++) {
        if (a[i].seq != b[i].seq || a[i].residual != b[i].residual || a[i].reason != b[i].reason) return false;
    }
    return true;
}

static bool same_nodes(const vector<Node> &a, const vector<Node> &b) {
    if (a.size() != b.size()) return false;
    for (size_t i = 0; i < a.size(); i++) {
        if (a[i].bssid != b[i].bssid || a[i].address != b[i].address) return false;
        if (a[i].x != b[i].x || a[i].y != b[i].y || a[i].offset != b[i].offset) return false;
    }
    return true;
}

static string into_of(const Place &p) { return p.into ? *p.into : string(INTO_WALK); }

bool placement_changed(const Place *prev, const Place &next) {
    if (prev == NULL) return true;
    if (prev->grade != next.grade || prev->frame != next.frame) return true;
    if (std::fabs(prev->tx - next.tx) > 1e-3 || std::fabs(prev->ty - next.ty) > 1e-3) return true;
    if (std::fabs(prev->scale - next.scale) > 1e-4) return true;
    if (yaw_changed(prev->yaw, next.yaw)) return true;
    if (opt_changed_d(prev->residual, next.residual, 1e-3)) return true;
    if (opt_changed_d(prev->rejected_scale, next.rejected_scale, 1e-4)) return true;
    if (prev->seqs != next.seqs) return true;
    if (prev->fix_count != next.fix_count || prev->span_ms != next.span_ms) return true;
    if (opt_changed_d(prev->spread, next.spread, 1e-3)) return true;
    if (opt_changed_d(prev->accuracy, next.accuracy, 1e-3)) return true;
    if (prev->compass_rejected != next.compass_rejected || prev->reject_reason != next.reject_reason) return true;
    if (next.field_ut.ok && (!prev->field_ut.ok || std::fabs(prev->field_ut.v - next.field_ut.v) >= 5)) return true;
    if (opt_changed_d(prev->heading_spread, next.heading_spread, 0.05)) return true;
    if (!same_rejects(prev->rejected, next.rejected) || !same_nodes(prev->nodes, next.nodes)) return true;
    if (opt_changed_d(prev->rssi_offset, next.rssi_offset, 1e-3)) return true;
    if (prev->near != next.near || prev->bridge != next.bridge) return true;
    if (into_of(*prev) != into_of(next) || prev->geometry != next.geometry) return true;
    if (opt_changed_d(prev->heading_drift, next.heading_drift, 1e-6)) return true;
    if (prev->moving_count != next.moving_count) return true;
    if (opt_changed_d(prev->vertical, next.vertical, 1e-3)) return true;
    if (opt_changed_d(prev->stop_n_eff, next.stop_n_eff, 1e-3)) return true;
    if (opt_changed_d(prev->stop_rho, next.stop_rho, 1e-4)) return true;
    if (prev->stop_source != next.stop_source) return true;
    return false;
}
