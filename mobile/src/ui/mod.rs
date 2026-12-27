use super::{exchange, focus_at, snapshot};
use gpui::{prelude::*, *};
use std::time::Instant;
use turtle_core::{Engine, Phase};
mod bottom_bar;
mod mode_menu;
mod overlays;
mod panels;
mod record;
mod settings;
mod slider;
mod state;
mod theme;
mod top_bar;
mod widgets;
use panels::Panel;
use settings::Setting;
use state::Snapshot;
use theme::*;
use widgets::*;
pub(super) struct Deck {
    pub(super) engine: Engine,
    pub(super) data: String,
    pub(super) clock: Instant,
    pub(super) tick: u64,
    drag: Option<i32>,
    last_check: i32,
    panel: Option<Panel>,
    choice: Option<Setting>,
    black: bool,
    marker: Option<Point<Pixels>>,
    notice: String,
}
impl Deck {
    pub(super) fn new() -> Self {
        Self {
            engine: Engine::default(),
            data: snapshot(),
            clock: Instant::now(),
            tick: 0,
            drag: None,
            last_check: 0,
            panel: None,
            choice: None,
            black: false,
            marker: None,
            notice: String::new(),
        }
    }
    fn open(&mut self, p: Panel) {
        self.choice = None;
        self.notice.clear();
        self.panel = if self.panel == Some(p) { None } else { Some(p) };
    }
    fn send(&mut self, code: i32) {
        if exchange(code).is_err() {
            self.notice = "Camera unavailable".into();
        }
    }
}
impl Render for Deck {
    fn render(&mut self, _window: &mut Window, cx: &mut Context<Self>) -> impl IntoElement {
        let s = Snapshot::parse(&self.data);
        let now = self.clock.elapsed().as_millis() as u64;
        self.engine.observe(s.status, now);
        #[cfg(debug_assertions)]
        if s.check != self.last_check {
            self.last_check = s.check;
            let target = s.check % 100;
            self.choice = None;
            self.notice.clear();
            self.panel = [
                None,
                Some(Panel::Mode),
                Some(Panel::Lens),
                Some(Panel::Resolution),
                Some(Panel::Fps),
                Some(Panel::Codec),
                Some(Panel::Rate),
                Some(Panel::Color),
                Some(Panel::Lut),
                Some(Panel::Assist),
                Some(Panel::Preview),
                Some(Panel::Histogram),
                Some(Panel::Shutter),
                Some(Panel::Iso),
                Some(Panel::Focus),
                Some(Panel::Wb),
                Some(Panel::Audio),
                Some(Panel::General),
                Some(Panel::Info),
            ]
            .get(target as usize)
            .copied()
            .flatten();
            if target == 21 && s.v[1] == 0 {
                self.panel = Some(Panel::Iso);
                _window.defer(cx, |window, cx| {
                    let Some(b) = slider::ISO_BOUNDS.with(|v| v.get()) else {
                        return;
                    };
                    let mut position = b.center();
                    position.x = b.origin.x + b.size.width * 0.2;
                    window.dispatch_event(
                        PlatformInput::MouseDown(MouseDownEvent {
                            button: MouseButton::Left,
                            position,
                            click_count: 1,
                            ..Default::default()
                        }),
                        cx,
                    );
                    position.x = b.origin.x + b.size.width * 0.63;
                    window.dispatch_event(
                        PlatformInput::MouseMove(MouseMoveEvent {
                            position,
                            pressed_button: Some(MouseButton::Left),
                            ..Default::default()
                        }),
                        cx,
                    );
                    window.dispatch_event(
                        PlatformInput::MouseUp(MouseUpEvent {
                            button: MouseButton::Left,
                            position,
                            click_count: 1,
                            ..Default::default()
                        }),
                        cx,
                    );
                });
            }
            if target == 19 {
                _window.defer(cx, |window, cx| {
                    let bounds = window.viewport_size();
                    let position = point(bounds.width - px(PAD + REC / 2.), bounds.height / 2.);
                    window.dispatch_event(
                        PlatformInput::MouseDown(MouseDownEvent {
                            button: MouseButton::Left,
                            position,
                            click_count: 1,
                            ..Default::default()
                        }),
                        cx,
                    );
                    window.dispatch_event(
                        PlatformInput::MouseUp(MouseUpEvent {
                            button: MouseButton::Left,
                            position,
                            click_count: 1,
                            ..Default::default()
                        }),
                        cx,
                    );
                });
            }
        }
        let active = matches!(self.engine.phase, Phase::Raw | Phase::Recording);
        if !active && self.black {
            self.send(8);
            self.black = false;
        }
        let mut root = div()
            .relative()
            .size_full()
            .overflow_hidden()
            .bg(rgba(CLEAR))
            .text_color(rgb(TEXT))
            .text_size(px(BODY))
            .child(div().absolute().size_full().id("target").on_mouse_down(
                MouseButton::Left,
                cx.listener(|this, event: &MouseDownEvent, window, cx| {
                    if this.panel.take().is_none() {
                        let bounds = window.viewport_size();
                        focus_at(
                            (f32::from(event.position.x) * 10000. / f32::from(bounds.width)) as i32,
                            (f32::from(event.position.y) * 10000. / f32::from(bounds.height))
                                as i32,
                        );
                        this.marker = Some(event.position);
                    }
                    this.choice = None;
                    this.notice.clear();
                    cx.notify();
                }),
            ));
        root = root
            .child(top_bar::bar(&s, cx))
            .child(bottom_bar::bar(&s, cx))
            .child(self.overlays(&s, cx))
            .child(mode_menu::menu(&s, cx))
            .child(self.record(&s, cx));
        if let Some(panel) = self.panel {
            root = root.child(self.popup(&s, panel, cx));
        }
        if self.black {
            root = root.child(
                div()
                    .id("wake")
                    .absolute()
                    .size_full()
                    .bg(rgb(CLEAR))
                    .occlude()
                    .on_click(cx.listener(|this, _, _, cx| {
                        this.black = false;
                        this.send(8);
                        cx.notify();
                    })),
            );
        }
        root
    }
}
