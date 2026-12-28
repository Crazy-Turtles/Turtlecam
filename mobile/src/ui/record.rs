use super::*;
impl Deck {
    pub fn record(&self, s: &Snapshot, cx: &mut Context<Self>) -> Div {
        let active = matches!(self.engine.phase, Phase::Recording | Phase::Raw);
        let label = match self.engine.phase {
            Phase::Starting => "Starting",
            Phase::Saving => "Saving",
            Phase::Opening => "Opening",
            Phase::Error | Phase::Denied => "Retry",
            Phase::Raw | Phase::Recording => "Stop",
            _ => "REC",
        };
        let flip = s.options[38].iter().position(|v| *v != s.v[38]);
        let enabled = !s.busy();
        let mut rail = div()
            .absolute()
            .right(px(PAD))
            .top(relative(if self.compact && self.panel.is_some() {
                0.31
            } else {
                0.5
            }))
            .mt(px(-REC / 2.))
            .flex()
            .when(self.compact && self.panel.is_some(), |d| {
                d.flex_row_reverse()
            })
            .when(!self.compact || self.panel.is_none(), |d| d.flex_col())
            .items_center()
            .gap(px(GAP));
        rail = rail
            .child(
                div()
                    .id("record")
                    .size(px(REC))
                    .rounded_full()
                    .border_4()
                    .border_color(rgb(TEXT))
                    .flex()
                    .items_center()
                    .justify_center()
                    .bg(rgba(GLASS))
                    .child(
                        div()
                            .size(px(if active { REC / 2. } else { REC - PAD * 2. }))
                            .rounded(px(if active { GAP } else { REC }))
                            .bg(rgb(if active { RED } else { TEXT })),
                    )
                    .on_click(cx.listener(|this, _, _, cx| {
                        this.panel = None;
                        this.choice = None;
                        if this.engine.phase == Phase::Raw {
                            this.send(9)
                        } else if let Some(cmd) = this.engine.press() {
                            this.send(cmd as i32);
                        }
                        cx.notify();
                    })),
            )
            .child(hint(if s.countdown>0 {format!("{} s · Cancel", s.countdown)} else {label.into()}));
        if enabled && self.panel.is_none() {
            let mut library=button(83, if s.thumbnail.is_some() { "" } else { "Clips" },cx,|d| d.send(6301))
                .bg(rgba(GLASS));
            if let Some(path)=&s.thumbnail {
                library=library.child(img(path.clone()).size(px(TOUCH)).rounded_md().object_fit(ObjectFit::Cover));
            }
            rail=rail.child(library);
        }
        if active {
            rail.child(
                button(81, "Dim", cx, |d| {
                    d.send(7);
                    d.black = true;
                })
                .bg(rgba(GLASS)),
            )
        } else {
            rail.child(
                button(82, "Flip", cx, move |d| {
                    if enabled && flip.is_some() {
                        d.send(3800 + flip.unwrap() as i32)
                    } else {
                        d.open(Panel::Lens)
                    }
                })
                .text_color(rgb(if enabled && flip.is_some() { TEXT } else { DIM }))
                .bg(rgba(GLASS)),
            )
        }
    }
}
