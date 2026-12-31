use super::*;
pub fn bar(s: &Snapshot, compact: bool, cx: &mut Context<Deck>) -> Div {
    let direct = s.v[72] == 5;
    let encoded = matches!(s.v[72], 0 | 3 | 5);
    let mut bar = band()
        .top_0()
        .pr(px(48.))
        .when(compact, |d| d.pr_1().justify_around());
    for (i, p) in [
        Panel::Preview,
        Panel::Assist,
        Panel::Preview,
        Panel::Color,
        Panel::Histogram,
        Panel::Info,
    ]
    .into_iter()
    .enumerate()
    {
        if i == 0 {
            let label = match (s.level_on, s.tilt) {
                (false, _) => "Level".to_owned(),
                (true, 90) => "Tilt".to_owned(),
                _ => format!("{}°", s.tilt),
            };
            bar = bar.child(button(95, label, cx, |d| d.send(15))
                .when(s.level_on, |el| el.bg(rgba(SELECT))
                    .text_color(rgb(if s.tilt.abs() <= 1 { 0x51ed88 } else { ACCENT }))));

            bar = bar.child(button(10, if !s.output_preview { "Output" } else if s.grade_state == 1 { "Grade" } else { "Monitor" }, cx, |d| d.send(14))
                .when(s.output_preview, |el| el.bg(rgba(SELECT))));
            continue;
        }
        let mut item = button(10 + i, if i == 3 { "COLOR" } else { "" }, cx, move |d| {
            d.open(p);
        });
        if i != 3 {
            item = item.child(icon(i));
        }
        bar = bar.child(item);
    }
    let icons = bar;
    let labels = band().top(px(TOUCH)).justify_around();
    let mut both = div()
        .absolute()
        .top_0()
        .left_0()
        .right_0()
        .h(px(TOUCH * 2.));
    let bar = if compact {
        both = both.child(icons);
        labels
    } else {
        icons.child(div().flex_1())
    };
    let bar = bar
        .child(chip(
            20,
            Panel::Codec,
            if encoded {
                s.value(12)
            } else if s.v[72] == 4 {
                s.value(44)
            } else {
                "RAW16".into()
            },
            cx,
        ))
        .child(chip(
            21,
            Panel::Rate,
            if encoded { s.value(13) } else { "—".into() },
            cx,
        ))
        .child(chip(
            22,
            Panel::Color,
            if direct { s.value(73) } else { "Color".into() },
            cx,
        ))
        .child(chip(
            23,
            Panel::Lut,
            if s.v[43] == 0 {
                "No LUT".into()
            } else {
                "LUT on".into()
            },
            cx,
        ));
    if compact {
        both.child(bar)
    } else {
        bar
    }
}
