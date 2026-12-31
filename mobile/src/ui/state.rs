use super::settings::name;
#[derive(Clone)]
pub struct Snapshot {
    pub tilt: i32,
    pub level_on: bool,
    pub source_status: i32,
    pub fragmented: bool,
    pub pixel_limit: i32,
    pub grade_state: i32,
    pub output_preview: bool,
    pub convert25: bool,
    pub countdown: i32,
    pub thumbnail: Option<std::path::PathBuf>,
    pub recommended: bool,
    pub zoom: (i32, i32, i32),
    pub angle: i32,
    pub angle_during_take: i32,
    pub mute_drop_warning: bool,
    pub battery: i32,
    pub heat: Option<i32>,
    pub check: i32,
    pub v: [i32; 104],
    pub options: Vec<Vec<i32>>,
    pub status: u32,
    pub iso: i32,
    pub us: i32,
    pub manual_iso: i32,
    pub seconds: i32,
    pub frames: i32,
    pub warning: String,
    pub drops: i32,
    pub focus: i32,
    pub measured: i32,
    pub fps: i32,
    pub clip: i32,
    pub sensor: bool,
    pub locked: bool,
    pub size: (i32, i32),
    pub raw: (i32, i32),
    pub lenses: Vec<String>,
    pub custom: bool,
    pub minutes: i32,
}
impl Snapshot {
    pub fn parse(input: &str) -> Self {
        let mut fields = input.split(';');
        let mut num = || {
            fields
                .next()
                .and_then(|v| v.parse::<i32>().ok())
                .unwrap_or_default()
        };
        let status = num() as u32;
        let iso = num();
        let us = num();
        let manual_iso = num();
        let manual_us = num();
        let min_iso = num();
        let max_iso = num();
        let min_us = num();
        let max_us = num();
        let frames = num();
        let _burst = num();
        let _result = num();
        let minutes = num();
        let _legacy_level = num();
        let warning = fields.next().unwrap_or_default().to_owned();
        let mut next = || {
            fields
                .next()
                .and_then(|v| v.parse().ok())
                .unwrap_or_default()
        };
        let seconds = next();
        let _remaining: i32 = next();
        let drops = next();
        let focus = next();
        let measured = next();
        let mut s = Self {
            tilt: 90,
            level_on: false,
            source_status: 0,
            fragmented: false,
            pixel_limit: 0,
            grade_state: 0,
            output_preview: false,
            convert25: false,
            countdown: 0,
            thumbnail: None,
            recommended: false,
            zoom: (1000, 1000, 1000),
            angle: 0,
            angle_during_take: 0,
            mute_drop_warning: false,
            battery: -1,
            heat: None,
            check: 0,
            v: [0; 104],
            options: vec![vec![]; 104],
            status,
            iso,
            us,
            manual_iso,
            seconds,
            frames,
            minutes,
            warning,
            drops,
            focus,
            measured,
            fps: 0,
            clip: -1,
            sensor: false,
            locked: false,
            raw: (0, 0),
            size: (0, 0),
            lenses: vec![],
            custom: false,
        };
        for row in fields {
            if let Some(path)=row.strip_prefix("-13,") {
                if !path.is_empty() { s.thumbnail=Some(path.into()); }
                continue;
            }
            let mut n = row.split(',').filter_map(|x| x.parse::<i32>().ok());
            let (Some(key), Some(val)) = (n.next(), n.next()) else {
                continue;
            };
            match key {
                -15 => {
                    s.level_on = val == 1;
                    s.tilt = n.next().unwrap_or(90);
                }
                -16 => s.source_status = val,
                -19 => s.fragmented = val == 1,
                -18 => s.pixel_limit = val,
                -17 => s.grade_state = val,
                -14 => s.output_preview = val == 1,
                -12 => s.recommended = val == 1,
                -11 => s.countdown = val,
                -10 => s.mute_drop_warning = val == 1,
                -7 => {
                    s.angle = val;
                    s.angle_during_take = n.next().unwrap_or(0);
                }
                -9 => {
                    s.battery = val;
                    let heat = n.next();
                    s.heat = heat.filter(|_| n.next() == Some(1));
                }
                -8 => s.zoom = (val, n.next().unwrap_or(1000), n.next().unwrap_or(1000)),
                -6 => s.convert25 = val == 1,
                -5 => s.check = val,
                -1 => s.raw = (val, n.next().unwrap_or(0)),
                -2 => s.size = (val, n.next().unwrap_or(0)),
                -3 => s.custom = val == 1,
                -4 => {
                    s.fps = val;
                    s.clip = n.next().unwrap_or(-1);
                    s.sensor = n.next() == Some(1);
                    s.locked = n.next() == Some(1);
                }
                -199..=-100 => {
                    let side = if n.next() == Some(1) { "Front" } else { "Rear" };
                    s.lenses.push(if val > 0 {
                        format!("{side} {:.1} mm", val as f32 / 100.)
                    } else {
                        format!("{side} {}", -key - 99)
                    });
                }
                0..=103 => {
                    s.v[key as usize] = val;
                    s.options[key as usize] = n.collect();
                }
                _ => {}
            }
        }
        s.v[1] = manual_iso;
        s.v[2] = manual_us;
        if min_iso > 0 {
            s.options[1] = vec![
                0, min_iso, max_iso, 50, 64, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800,
                1000, 1250, 1600, 2000, 2500, 3200, 6400,
            ];
            s.options[1].retain(|v| *v == 0 || (*v >= min_iso && *v <= max_iso));
            s.options[2] = vec![
                0,
                min_us,
                max_us,
                500,
                1000,
                2000,
                4000,
                8000,
                8333,
                10000,
                12500,
                16667,
                20000,
                20833,
                25000,
                33333,
                500000 / s.v[11].max(1),
            ];
            let max = max_us.min(
                1000000
                    / if s.convert25 && s.v[11] == 25 {
                        30
                    } else {
                        s.v[11].max(1)
                    },
            );
            s.options[2].push(max);
            s.options[2].retain(|v| *v == 0 || (*v >= min_us && *v <= max));
            for k in [1, 2] {
                s.options[k].sort();
                s.options[k].dedup();
            }
        }
        s
    }
    pub fn busy(&self) -> bool {
        !matches!(self.status & 255, 1 | 5)
    }
    pub fn label(&self, k: usize, v: i32) -> String {
        let (w, h) = self.raw;
        match k {
            1 | 2 if v == 0 => "Auto".into(),
            1 => v.to_string(),
            2 if self.v[32] == 1 => format!("{:.1}°", v as f64 * self.v[11] as f64 * 0.00036),
            2 => format!("1/{:.0}", 1e6 / v as f64),
            22 if v == self.v[22] && self.v[72]==5 => format!("{:.2}× crop", self.zoom.0 as f32 / 1000.),
            22 if v == self.v[22] && matches!(self.v[72], 0 | 3) => format!("{:.2}×", self.zoom.0 as f32 / 1000.),
            38 => self
                .lenses
                .get(v as usize)
                .cloned()
                .unwrap_or_else(|| "Lens".into()),
            10 => format!("{} × {v}", self.size.0 * v / self.size.1.max(1)),
            45 => {
                let scale = 1 << v;
                let height = match self.v[61] {
                    1 | 3 => (w * 9 / 16).min(h) / 8 * 8,
                    2 => (w * 100 / 239).min(h) / 8 * 8,
                    _ => h,
                };
                if v == 0 && self.v[61] == 0 {
                    format!("Full sensor · {w} × {h}")
                } else {
                    format!("{} × {}", w / scale, height / scale)
                }
            }
            71 if v == 1 => format!("Full sensor · {w} × {h}"),
            71 if v == 0 => format!("{} × {}", w / 2, h / 2),
            _ => name(k, v),
        }
    }
    pub fn value(&self, k: usize) -> String {
        if k == 12 && self.v[72] == 5 {
            return "HEVC 10-bit".into();
        }
        if k == 13 && self.v[66] == 0 {
            return "CQ".into();
        }
        if self.options[k].is_empty() {
            return "—".into();
        }
        self.label(k, self.v[k])
    }
    pub fn clipping(&self) -> String {
        if self.v[74] == 0 {
            return "Clip off".into();
        }
        if self.clip < 0 {
            return "Sampling…".into();
        }
        format!(
            "{} {:.1}%",
            if self.sensor { "Clip" } else { "Approx." },
            self.clip as f32 / 10.
        )
    }
}
