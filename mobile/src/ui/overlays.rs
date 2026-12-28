use super::*;
impl Deck {
    pub fn overlays(&self, s: &Snapshot, cx: &mut Context<Self>) -> Div {
        let raw = self.engine.phase == Phase::Raw;
        let sec = if raw {
            s.seconds.max(0) as u64
        } else {
            self.engine.elapsed(self.clock.elapsed().as_millis() as u64)
        };
        let mut meter = div().flex().gap(px(GAP / 2.)).items_end();
        for i in 0..8 {
            meter = meter.child(
                div()
                    .w(px(GAP / 2.))
                    .h(px(GAP + i as f32 * 2.))
                    .bg(rgb(if self.bars > i { ACCENT } else { DIM })),
            );
        }
        let msg = if !self.notice.is_empty() {
            self.notice.clone()
        } else if !s.warning.is_empty() {
            s.warning.clone()
        } else if raw {
            format!("{} frames · {} dropped", s.frames, s.drops)
        } else if s.v[72] == 4 {
            format!("~{} MB/s before packing", s.v[0])
        } else {
            String::new()
        };
        let mut overlay = div()
            .absolute()
            .top(px(self.bar_height() + GAP))
            .left(px(PAD))
            .right(px(PAD))
            .flex()
            .items_center()
            .justify_between()
            .child(
                button(60, "", cx, |d| d.open(Panel::Audio))
                    .bg(rgba(GLASS))
                    .child(meter),
            )
            .child(
                div()
                    .min_w_0()
                    .flex_shrink(1.)
                    .bg(rgba(GLASS))
                    .rounded_md()
                    .px_2()
                    .py_1()
                    .text_size(px(SMALL))
                    .child(format!(
                        "{:02}:{:02}:{:02}   {}",
                        sec / 3600,
                        sec / 60 % 60,
                        sec % 60,
                        msg
                    )),
            )
            .child(chip(61, Panel::Histogram, s.clipping(), cx).bg(rgba(GLASS)));
        if let Some(pos) = self.marker.filter(|_| s.focus > 0) {
            overlay = overlay.child(
                div()
                    .absolute()
                    .left(pos.x - px(PAD + TOUCH / 2.))
                    .top(pos.y - px(self.bar_height() + TOUCH / 2. + GAP))
                    .size(px(TOUCH))
                    .rounded_full()
                    .border_2()
                    .border_color(rgb(if s.focus == 4 { RED } else { ACCENT })),
            );
        }
        overlay
    }
}
