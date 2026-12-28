use super::*;
pub fn bar(s: &Snapshot, compact: bool, cx: &mut Context<Deck>) -> Div {
    let size = match s.v[72] {
        4 => s.value(45),
        5 => s.value(71),
        1 | 2 => format!("{} × {}", s.raw.0, s.raw.1),
        _ => s.value(10),
    };
    let mut both = div()
        .absolute()
        .bottom_0()
        .left_0()
        .right_0()
        .h(px(TOUCH * 2.));
    let mut bar = band().bottom_0().justify_between();
    for (i, (p, title, value, changed)) in [
        (Panel::Lens, "LENS", s.value(38), false),
        (Panel::Resolution, "SIZE", size, false),
        (Panel::Fps, "FPS", s.v[11].to_string(), false),
        (Panel::General, "SETTINGS", "General".into(), false),
        (Panel::Shutter, "SHUTTER", s.label(2, s.us), s.v[2] != 0),
        (Panel::Iso, "ISO", s.iso.to_string(), s.v[1] > 0),
        (
            Panel::Focus,
            "FOCUS",
            s.value(23),
            s.v[23] >= 0 || s.v[69] == 1,
        ),
        (
            Panel::Wb,
            "WB",
            if s.v[64] > 0 {
                s.value(64)
            } else {
                s.value(21)
            },
            s.v[64] > 0,
        ),
    ]
    .into_iter()
    .enumerate()
    {
        if compact && i == 4 {
            both = both.child(bar);
            bar = band().bottom(px(TOUCH)).justify_between();
        }
        bar = bar.child(
            button(30 + i, "", cx, move |d| d.open(p))
                .flex_col()
                .child(
                    div()
                        .text_color(rgb(if changed || p == Panel::Iso && s.iso > 800 { ACCENT } else { TEXT }))
                        .child(value),
                )
                .child(hint(title)),
        );
    }
    let lock = s.v[67] == 1 && !matches!(s.v[72], 1 | 2);
    let enabled = Setting::AeLock.enabled(s).is_ok();
    let bar = bar.child(
        button(
            39,
            if s.locked {
                "AE held"
            } else if matches!(s.v[72], 1 | 2) || s.options[67].is_empty() {
                "AE —"
            } else if lock {
                "Lock on REC: On"
            } else {
                "Lock on REC: Off"
            },
            cx,
            move |d| {
                if enabled {
                    d.send(if lock { 6701 } else { 6700 })
                } else {
                    d.open(Panel::Shutter)
                }
            },
        )
        .text_color(rgb(if lock { ACCENT } else { DIM })),
    );
    if compact {
        both.child(bar)
    } else {
        bar
    }
}
