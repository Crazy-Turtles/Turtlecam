use super::*;
impl Deck {
    pub fn overlays(&self, s: &Snapshot, cx: &mut Context<Self>) -> Div {
        let raw = self.engine.phase == Phase::Raw;
        let sec = if raw {
            s.seconds.max(0) as u64
        } else {
            self.engine.elapsed(self.clock.elapsed().as_millis() as u64)
        };
        let mut meter = div().flex().flex_col().justify_center();
        let stereo = self.bars[2] == 1;
        for channel in 0..if stereo {2} else {1} {
            let label = if !stereo {"M"} else if channel==0 {"L"} else {"R"};
            let mut row = div().flex().items_center().gap(px(1.)).text_size(px(SMALL))
                .child(div().w(px(10.)).child(label));
            for i in 0..14 {
                let color = if self.bars[channel]<=i { METER_IDLE } else if i>=13 {RED} else if i>=11 {ACCENT} else {METER_GREEN};
                row=row.child(div().w(px(3.)).h(px(7.)).bg(rgb(color)));
            }
            meter=meter.child(row);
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
        let timecode=format!("{:02}:{:02}:{:02}",sec/3600,sec/60%60,sec%60);
        let quarter_turn=s.angle_during_take;
        // Limit the first on-device SVG check to the timer. Camera controls and
        // their hit targets stay in the standard layout until this is qualified.
        let mut timer=div().flex().justify_center().items_center();
        if matches!(s.status & 255,3 | 8 | 4) && quarter_turn!=0 {
            let svg_text=format!(r##"<svg xmlns="http://www.w3.org/2000/svg" width="56" height="56" viewBox="0 0 56 56"><text x="28" y="32" fill="#ffffff" font-family="sans-serif" font-size="11" text-anchor="middle">{timecode}</text></svg>"##);
            timer=timer.size(px(56.)).child(svg().data(svg_text.as_bytes()).size(px(56.))
                .text_color(rgb(TEXT))
                .with_transformation(Transformation::rotate(radians(-(quarter_turn as f32).to_radians()))));
        }else{
            timer=timer.child(timecode);
        }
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
                    .when(s.source_status != 0, |d| d.child(match s.source_status {
                        1 => "RAW · ¼ SDR 8-bit",
                        2 => "Output · delayed",
                        4 => "GPU · ¼ SDR 8-bit",
                        5 => "GPU · ¼ FP16 → SDR",
                        6 => "HLG · 10-bit Output",
                        7 => "PQ · 10-bit Output",
                        _ => "ISP fallback",
                    }))
                    .child(div().flex().items_center().gap_1().child(timer).child(msg))
                    .child(format!(
                        "{}{}{}",
                        if s.minutes < 0 { "Laptop space unknown".to_string() } else { format!("~{} min free",s.minutes) },
                        if (0..=100).contains(&s.battery) { format!(" · {}% battery", s.battery) } else { String::new() },
                        s.heat.map(|heat| format!(" · Heat {heat}%")).unwrap_or_default(),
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
