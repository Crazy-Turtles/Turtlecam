use super::*;
pub fn hint(text: impl Into<SharedString>) -> Div {
    div()
        .text_color(rgb(DIM))
        .text_size(px(SMALL))
        .child(text.into())
}
pub fn band() -> Div {
    div()
        .absolute()
        .left_0()
        .right_0()
        .h(px(TOUCH))
        .bg(rgba(GLASS))
        .flex()
        .items_center()
        .px_1()
}
pub fn button(
    id: usize,
    label: impl Into<SharedString>,
    cx: &mut Context<Deck>,
    press: impl Fn(&mut Deck) + 'static,
) -> Stateful<Div> {
    let label = label.into();
    div()
        .id(("control", id))
        .h(px(TOUCH))
        .min_w(px(TOUCH))
        .flex_shrink_0()
        .px_1()
        .rounded_md()
        .flex()
        .items_center()
        .justify_center()
        .text_size(px(SMALL))
        .when(!label.is_empty(), |el| el.child(label))
        .active(|b| b.bg(rgba(SELECT)))
        .on_click(cx.listener(move |d, _, _, cx| {
            d.notice.clear();
            press(d);
            cx.notify()
        }))
}
pub fn chip(id: usize, panel: Panel, label: String, cx: &mut Context<Deck>) -> Stateful<Div> {
    button(id, label, cx, move |d| d.open(panel))
}
pub fn icon(id: usize) -> Div {
    let mut art = div().size(px(ICON)).relative();
    let shapes: &[(f32, f32, f32, f32)] = match id {
        0 => &[
            (0., 0., 7., 2.),
            (0., 0., 2., 7.),
            (11., 16., 7., 2.),
            (16., 11., 2., 7.),
            (0., 16., 7., 2.),
            (11., 0., 7., 2.),
        ],
        1 => &[
            (1., 9., 2., 7.),
            (6., 4., 2., 12.),
            (11., 1., 2., 15.),
            (15., 3., 3., 2.),
        ],
        2 => &[(1., 3., 16., 2.), (1., 13., 16., 2.), (7., 7., 4., 4.)],
        4 => &[
            (1., 11., 3., 5.),
            (5., 6., 3., 10.),
            (9., 2., 3., 14.),
            (13., 8., 3., 8.),
        ],
        _ => &[(8., 2., 3., 3.), (8., 7., 3., 9.)],
    };
    for &(x, y, w, h) in shapes {
        art = art.child(
            div()
                .absolute()
                .left(px(x))
                .top(px(y))
                .w(px(w))
                .h(px(h))
                .rounded_sm()
                .bg(rgb(TEXT)),
        );
    }
    art
}
fn action(id: usize, title: &str, cmd: i32, s: &Snapshot, cx: &mut Context<Deck>) -> Stateful<Div> {
    let off = s.busy() || (cmd == 13 && s.v[72] != 5) || (cmd == 6201 && matches!(s.v[72], 1 | 2));
    button(
        id,
        if off {
            format!(
                "{title} · {}",
                if s.busy() {
                    "Stop recording"
                } else if cmd == 13 {
                    "Direct Log only"
                } else {
                    "Video only"
                }
            )
        } else {
            title.to_owned()
        },
        cx,
        move |d| {
            if !off {
                d.send(cmd);
                d.panel = None;
                d.choice = None;
            }
        },
    )
    .text_color(rgb(if off { DIM } else { ACCENT }))
}
fn row(k: Setting, s: &Snapshot, cx: &mut Context<Deck>) -> Stateful<Div> {
    let key = k.key();
    let reason = k.enabled(s).err();
    let value = s.value(key);
    let toggle = k.values(s).len() == 2
        && k.values(s).contains(&0)
        && k.values(s).contains(&1)
        && matches!(key,14|24..=26|42|49|52|56|59|67..=69|74|75|83|84);
    let next = if s.v[key] == k.values(s).first().copied().unwrap_or(-1) {
        1
    } else {
        0
    };
    button(100 + key, "", cx, move |d| {
        if reason.is_none() {
            if toggle {
                d.send((key * 100 + next) as i32)
            } else {
                d.choice = Some(k)
            }
        }
    })
    .w_full()
    .justify_between()
    .text_color(rgb(if reason.is_some() { DIM } else { TEXT }))
    .child(
        div()
            .flex()
            .flex_col()
            .child(k.title())
            .when(reason.is_none() && key == 52, |b| {
                b.child(hint("Start here, then press Home or Power"))
            })
            .when(reason.is_none() && key == 75, |b| {
                b.child(hint("Monitors saved frames during a take"))
            })
            .when_some(reason, |b, why| b.child(hint(why))),
    )
    .child(
        if toggle && reason.is_none() && matches!(key, 52 | 68 | 69 | 75 | 83 | 84) {
            let on = s.v[key] == 1;
            div()
                .w(px(42.))
                .h(px(24.))
                .p(px(3.))
                .rounded_full()
                .flex()
                .items_center()
                .bg(rgb(if on { ACCENT } else { SWITCH_OFF }))
                .when(on, |d| d.justify_end())
                .child(
                    div()
                        .rounded_full()
                        .size(px(18.))
                        .bg(rgb(if on { CLEAR } else { TEXT })),
                )
        } else {
            div()
                .text_color(rgb(if reason.is_some() { DIM } else { ACCENT }))
                .child(value)
        },
    )
}
fn options(k: Setting, s: &Snapshot, cx: &mut Context<Deck>) -> Div {
    let key = k.key();
    let ruler = matches!(key, 1 | 2 | 23 | 64);
    let mut list = div().flex().flex_col().flex_shrink_0().w_full();
    if slider::supported(key) && !ruler {
        list = list.child(slider::slider(k, s, cx));
    }
    if key == 22 { return list; }
    let mut choices: Vec<_> = k.values(s).iter().copied().enumerate().collect();
    if key == 71 && !s.options[71].contains(&1) {
        choices.push((99, 1));
    }
    if key == 72 {
        choices = (0..=5)
            .map(|v| (s.options[72].iter().position(|x| *x == v).unwrap_or(99), v))
            .collect();
    }
    if matches!(key, 1 | 2 | 11 | 13 | 23 | 64) {
        choices.sort_by_key(|(_, v)| *v);
    }
    if key == 11 {
        list = list.child(hint(if s.convert25 {
            "25 fps output from 30 fps sensor"
        } else {
            "Supported by Camera2"
        }));
    }
    if ruler {
        list = list.child(slider::slider(k, s, cx));
        let mut picks = div().flex().flex_wrap();
        for &(ix, val) in &choices {
            if !match key {
                1 => matches!(val, 100 | 400 | 800 | 1600),
                2 => matches!(val, 10000 | 16667 | 20000 | 20833),
                23 => matches!(val, 0 | 10 | 20 | 40),
                _ => matches!(val, 3200 | 4800 | 5600 | 6500),
            } {
                continue;
            }
            let cmd = command(key, val, ix);
            picks = picks.child(button(10000 + ix, s.label(key, val), cx, move |d| {
                d.send(cmd);
                d.choice = None;
            }));
        }
        return list.child(picks);
    }
    for (i, (ix, val)) in choices.into_iter().enumerate() {
        if (key == 43 && val == 3) || (key == 50 && val == 2) {
            continue;
        }
        let reason = match (key, val) {
            (71, 1) if ix == 99 => Some("Full sensor exceeds encoder limits"),
            (72, _) if ix == 99 => Some("Sensor path unavailable"),
            (43, 6..=8) if s.v[72]!=5 => Some("Direct Log only"),
            (43, 6) if s.v[73]!=0 => Some("Select S-Log3"),
            (43, 7) if s.v[73]!=1 => Some("Select HLG"),
            (43, 8) if s.v[73]!=5 => Some("Select LogC3"),
            (43, 2) if !s.custom => Some("Import a LUT first"),
            (45, 2) if s.v[44] != 1 => Some("Requires RAW10"),
            (61, 3) if s.raw.0 != 3840 => Some("Requires 3840 sensor"),
            (34, 0) => continue,
            _ => None,
        };
        let cmd = command(key, val, ix);
        let selected = val == s.v[key];
        let text = if ruler {
            format!(
                "{}   {}",
                if i % 5 == 0 { "━━━━" } else { "━━" },
                s.label(key, val)
            )
        } else {
            s.label(key, val)
        };
        list = list.child(
            button(1000 + i, text, cx, move |d| {
                if reason.is_none() {
                    d.send(cmd);
                    d.choice = None;
                    if key == 72 {
                        d.panel = None;
                    }
                }
            })
            .w_full()
            .justify_between()
            .text_color(rgb(if reason.is_some() {
                DIM
            } else if selected {
                ACCENT
            } else {
                TEXT
            }))
            .bg(rgba(if selected { SELECT } else { CLEAR }))
            .when_some(reason, |b, why| b.child(hint(why))),
        );
    }
    if key == 11 {
        let rates = [15, 20, 24, 25, 30, 48, 50, 60]
            .into_iter()
            .filter(|v| !s.options[11].contains(v))
            .map(|v| v.to_string())
            .collect::<Vec<_>>()
            .join("  ");
        list = list.child(hint(format!(
            "Unsupported · no fixed Camera2 range  {rates}"
        )));
    }
    list
}
fn command(key: usize, v: i32, ix: usize) -> i32 {
    if key <= 2 {
        if v == 0 {
            if key == 1 {100001} else {200000}
        } else {
            key as i32 * 100000 + v
        }
    } else {
        (key * 100 + ix) as i32
    }
}
impl Deck {
    pub fn popup(&self, s: &Snapshot, p: Panel, cx: &mut Context<Self>) -> impl IntoElement {
        let choice = self.choice.filter(|k| k.enabled(s).is_ok());
        let full = p == Panel::General;
        let right = matches!(
            p,
            Panel::Wb
                | Panel::Focus
                | Panel::Shutter
                | Panel::Iso
                | Panel::Color
                | Panel::Lut
                | Panel::Codec
                | Panel::Rate
                | Panel::Histogram
        );
        let title = choice.map(|k| k.title()).unwrap_or(p.title());
        let mut content = div()
            .id((
                "options",
                choice.map(|k| k.key()).unwrap_or(0) + 100 * p as usize,
            ))
            .flex_1()
            .min_h_0()
            .overflow_y_scroll()
            .flex()
            .flex_col();
        if let Some(k) = choice {
            content = content.child(options(k, s, cx));
        } else if p == Panel::Mode && !s.busy() {
            content = content.child(options(Setting::Mode, s, cx));
        } else {
            if p == Panel::Info {
                content = content
                    .child(format!(
                        "{} · {:.1} fps",
                        if s.minutes < 0 { "Laptop space unknown".to_string() } else { format!("~{} min free",s.minutes) },
                        s.fps as f32 / 10.
                    ))
                    .child(format!("{} frames · {} dropped", s.frames, s.drops));
                if s.measured > 0 && s.busy() && s.v[66] != 0 {
                    content = content.child(format!("Measured {} Mb/s", s.measured));
                }
            }
            if p == Panel::Fps {
                content = content.child(hint(format!("Sensor {:.1} fps", s.fps as f32 / 10.)));
            }
            if p == Panel::Histogram {
                content = content.child(hint(s.clipping()));
            }
            if p == Panel::Color {
                content = content.child(action(401, "Sony S-Log3", 13, s, cx));
            }
            for k in p.items() {
                if full {
                    let group = match k {
                        Setting::Screen => Some("RECORDING"),
                        Setting::RawFormat => Some("RAW"),
                        Setting::StopFlash => Some("WATCHDOG"),
                        _ => None,
                    };
                    if let Some(name) = group {
                        content = content.child(hint(name).mt_2().mb_1());
                    }
                }
                if matches!(k.key(), 1 | 2 | 23 | 64) && k.enabled(s).is_ok() {
                    content = content.child(options(*k, s, cx));
                } else {
                    content = content.child(row(*k, s, cx));
                }
            }
            if p==Panel::Color {
                if s.v[72]==5 {content=content.child(action(536,"Direct Log resampling",6323,s,cx));}
                content=if s.v[72]==5 && s.v[76]>0 {
                    content.child(action(533,"Spatial NR channels",6320,s,cx))
                } else {
                    content.child(hint("Spatial NR channels · enable Direct Log noise reduction"))
                };
            }
            if matches!(p,Panel::Iso | Panel::Shutter) {
                content=content.child(action(532,"Priority metering",6319,s,cx))
                    .child(action(534,"180° now + Auto ISO",6321,s,cx));
            }
            if matches!(p,Panel::Lens | Panel::Focus) {
                let focus=p==Panel::Focus;
                let start=if focus {6310} else {6314};
                let available=if focus {s.options[23].len()>1} else {matches!(s.v[72],0|3|5) && (s.v[72]==5 || s.options[22].len()>1)};
                if available {
                    for (i,label) in ["Save A","Recall A","Save B","Recall B"].iter().enumerate(){
                        content=content.child(button(520+i,*label,cx,move |d|d.send(start+i as i32)));
                    }
                } else {
                    content=content.child(hint("A/B marks unavailable for this lens or mode"));
                }
                if !focus {
                    if s.v[72]==5 && s.pixel_limit>0 {
                        content=content.child(hint(format!("1:1 at {:.2}×{}",s.pixel_limit as f32/1000.,
                            if s.zoom.0>s.pixel_limit {" · upscaled"} else {""})));
                    }
                    content=content.child(action(530,"Calibrate gyro · hold still 3.5 s",6309,s,cx))
                        .child(action(531,"Reset gyro calibration",6318,s,cx));
                }
            }
            match p {
                Panel::Focus if matches!(s.status & 255, 3 | 8) && s.v[23] < 0 && !s.options[69].is_empty() => {
                    content = content.child(button(409, if s.focus == 3 { "Unlock focus" } else { "Lock focus" }, cx, |d| d.send(10)));
                }
                Panel::Lut => {
                    content = content.child(action(402, "Import .cube or PNG", 4303, s, cx)).child(action(407,"LUT library",6307,s,cx)).child(action(408,"Lens color matrix",6308,s,cx))
                }
                Panel::General => {
                    if let Some(index) = s.options[50].iter().position(|v| *v == 2) {
                        content =
                            content.child(action(403, "Pair laptop", 5000 + index as i32, s, cx));
                    }
                    content = content.child(if s.recommended {
                        action(411, "Recommended for this phone", 6306, s, cx)
                    } else {
                        button(411, "Recommended for this phone", cx, |_| {})
                            .text_color(rgb(DIM)).child(hint(" · Run a passing preflight first"))
                    });
                    content = content
                        .child(action(535,if s.fragmented {"MP4 · Fragmented"} else {"MP4 · Segments + join"},6322,s,cx))
                        .child(action(404, "Clip library", 6301, s, cx))
                        .child(action(405, "Presets", 6302, s, cx))
                        .child(action(407, "Capture profile", 6303, s, cx))
                        .child(action(408, "Retry joins and exports", 6304, s, cx))
                        .child(action(406, "Run 10 s preflight", 6201, s, cx))
                        .child(action(410, if s.mute_drop_warning { "Enable frame drop warnings" } else { "Don't warn about frame drops again" }, 6305, s, cx));
                }
                _ => {}
            }
        }
        div()
            .id("popup")
            .absolute()
            .occlude()
            .flex()
            .flex_col()
            .p_2()
            .when(full, |d| d.size_full().top_0().left_0().px_4())
            .when(!full, |d| {
                let rows = if choice.is_some() {
                    6
                } else {
                    match p {
                        Panel::Codec => 1,
                        Panel::Info | Panel::Histogram => 2,
                        Panel::Audio | Panel::Fps => 3,
                        _ => 6,
                    }
                };
                let upper = !self.compact
                    && matches!(
                        p,
                        Panel::Codec
                            | Panel::Info
                            | Panel::Histogram
                            | Panel::Audio
                            | Panel::Assist
                            | Panel::Preview
                            | Panel::Color
                            | Panel::Lut
                            | Panel::Rate
                    );
                d.when(upper, |d| d.top(px(self.bar_height() + GAP)))
                    .when(!upper, |d| d.bottom(px(self.bar_height() + GAP)))
                    .h(px(TOUCH * (rows + 1) as f32 + PAD * 2.))
                    .max_h(relative(0.72))
                    .w(px(PANEL_W))
                    .rounded(px(ROUND))
                    .when(self.compact, |d| {
                        d.left(px(PAD))
                            .right(px(PAD))
                            .w_auto()
                            .max_h(relative(0.44))
                    })
                    .when(right && !self.compact, |d| d.right(px(REC + PAD * 2.)))
                    .when(!right, |d| d.left(px(PAD)))
            })
            .bg(rgba(if full { SETTINGS_BG } else { PANEL }))
            .child(
                div()
                    .flex()
                    .items_center()
                    .justify_between()
                    .child(title)
                    .child(button(
                        400,
                        if choice.is_some() { "Back" } else { "Close" },
                        cx,
                        |d| {
                            if d.choice.take().is_none() {
                                d.panel = None;
                            }
                        },
                    )),
            )
            .child(content)
    }
}
