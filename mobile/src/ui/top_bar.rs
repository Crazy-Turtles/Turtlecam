use super::*;
pub fn bar(s: &Snapshot, cx: &mut Context<Deck>) -> Div {
    let direct = s.v[72] == 5;
    let encoded = matches!(s.v[72], 0 | 3 | 5);
    let mut bar = band().top_0();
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
        let mut item = button(10 + i, if i == 3 { "HDR" } else { "" }, cx, move |d| {
            d.open(p);
            if i == 0 && d.panel.is_some() {
                d.choice = Some(Setting::Guides)
            }
        });
        if i != 3 {
            item = item.child(icon(i));
        }
        bar = bar.child(item);
    }
    bar.child(div().flex_1())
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
        ))
}
