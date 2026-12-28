use super::*;
pub fn menu(s: &Snapshot, height: f32, cx: &mut Context<Deck>) -> impl IntoElement {
    chip(50, Panel::Mode, s.value(72), cx)
        .child(
            div()
                .ml_2()
                .flex()
                .flex_col()
                .items_center()
                .child(div().w(px(2.)).h(px(2.)).bg(rgb(TEXT)))
                .child(div().w(px(6.)).h(px(2.)).bg(rgb(TEXT)))
                .child(div().w(px(10.)).h(px(2.)).bg(rgb(TEXT))),
        )
        .absolute()
        .bottom(px(height + PAD))
        .left(px(PAD))
        .bg(rgba(GLASS))
        .rounded_md()
}
