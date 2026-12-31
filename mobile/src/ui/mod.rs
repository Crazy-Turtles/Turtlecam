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
    pub(super) bars: [u8; 3],
    compact: bool,
    drag: Option<i32>,
    pinch_zoom: Option<f32>,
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
            bars: [0; 3],
            compact: false,
            drag: None,
            pinch_zoom: None,
            last_check: 0,
            panel: None,
            choice: None,
            black: false,
            marker: None,
            notice: String::new(),
        }
    }
    fn bar_height(&self) -> f32 {
        if self.compact {
            TOUCH * 2.
        } else {
            TOUCH
        }
    }
    fn open(&mut self, p: Panel) {
        self.choice = None;
        self.drag = None;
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
        self.compact = _window.viewport_size().width < px(680.);
        let mut s = Snapshot::parse(&self.data);
        // Keep the thumb under the finger between Java snapshot polls.
        if let Some(cmd) = self.drag {
            if cmd >= 100000 {
                s.v[(cmd / 100000) as usize] = cmd % 100000;
            } else {
                let key = (cmd / 100) as usize;
                if let Some(&v) = s.options[key].get((cmd % 100) as usize) {
                    s.v[key] = v;
                }
            }
        }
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
                    for (phase, x) in [
                        (TouchPhase::Started, 0.2),
                        (TouchPhase::Moved, 0.4),
                        (TouchPhase::Moved, 0.63),
                        (TouchPhase::Ended, 0.63),
                    ] {
                        window.dispatch_event(
                            PlatformInput::Touch(TouchEvent {
                                id: TouchId(1),
                                phase,
                                position: point(b.origin.x + b.size.width * x, b.center().y),
                                predicted_position: None,
                                force: None,
                            }),
                            cx,
                        );
                    }
                });
            }
            if target == 22 {
                self.panel = Some(Panel::General);
                _window.defer(cx, |window, cx| {
                    let size = window.viewport_size();
                    for (phase, y) in [
                        (TouchPhase::Started, 0.87),
                        (TouchPhase::Moved, 0.74),
                        (TouchPhase::Moved, 0.46),
                        (TouchPhase::Moved, 0.25),
                        (TouchPhase::Ended, 0.25),
                    ] {
                        window.dispatch_event(
                            PlatformInput::Touch(TouchEvent {
                                id: TouchId(1),
                                phase,
                                position: point(size.width * 0.5, size.height * y),
                                predicted_position: None,
                                force: None,
                            }),
                            cx,
                        );
                    }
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
        let gestures = cx.weak_entity();
        let mut root = div()
            .relative()
            .size_full()
            .overflow_hidden()
            .bg(rgba(CLEAR))
            .text_color(rgb(TEXT))
            .text_size(px(BODY))
            .child(div().absolute().size_full().id("target")
                .child(canvas(|b, _, _| b, move |_, bounds, window, _| {
                    let entity = gestures.clone();
                    window.on_mouse_event(move |e: &LongPressEvent, phase, window, cx| {
                        if phase != DispatchPhase::Bubble || !bounds.contains(&e.position) { return; }
                        let size = window.viewport_size();
                        let _ = entity.update(cx, |d, cx| {
                            if d.panel.is_none() && !d.black {
                                focus_at(
                                    (f32::from(e.position.x) * 10000. / f32::from(size.width)) as i32,
                                    (f32::from(e.position.y) * 10000. / f32::from(size.height)) as i32,
                                    true,
                                );
                                d.marker = Some(e.position);
                                cx.notify();
                            }
                        });
                    });
                }).absolute().size_full())
                .on_pinch(cx.listener(|d, e: &PinchEvent, _, cx| {
                    if d.panel.is_some() || d.black { d.pinch_zoom=None; return; }
                    match e.phase {
                        TouchPhase::Started => {
                            let s=Snapshot::parse(&d.data);
                            if matches!(s.v[72],0 | 3 | 5) && s.zoom.1 < s.zoom.2 {
                                d.pinch_zoom=Some(s.zoom.0 as f32 / 1000.);
                            }
                        }
                        TouchPhase::Moved => {
                            if let Some(value) = &mut d.pinch_zoom {
                                let s=Snapshot::parse(&d.data);
                                *value=(*value * (1. + e.delta)).clamp(s.zoom.1 as f32 / 1000.,s.zoom.2 as f32 / 1000.);
                                super::set_zoom(*value,false);
                            }
                        }
                        TouchPhase::Ended | TouchPhase::Cancelled => {
                            if let Some(value)=d.pinch_zoom.take() { super::set_zoom(value,true); }
                        }
                    }
                    cx.stop_propagation();
                }))
                .on_mouse_down(
                MouseButton::Left,
                cx.listener(|this, event: &MouseDownEvent, window, cx| {
                    if this.panel.take().is_none() {
                        let bounds = window.viewport_size();
                        if event.click_count == 2 && matches!(Snapshot::parse(&this.data).v[72], 0 | 3 | 5) {
                            super::set_zoom(1., true);
                            cx.notify();
                            return;
                        }
                        focus_at(
                            (f32::from(event.position.x) * 10000. / f32::from(bounds.width)) as i32,
                            (f32::from(event.position.y) * 10000. / f32::from(bounds.height))
                                as i32,
                            false,
                        );
                        this.marker = Some(event.position);
                    }
                    this.choice = None;
                    this.notice.clear();
                    cx.notify();
                }),
            ));
        root = root
            .child(top_bar::bar(&s, self.compact, cx))
            .child(bottom_bar::bar(&s, self.compact, cx))
            .child(self.overlays(&s, cx))
            .when(!self.compact || self.panel.is_none(), |d| {
                d.child(mode_menu::menu(&s, self.bar_height(), cx))
            })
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
