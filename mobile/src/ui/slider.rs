use super::*;
use std::{cell::Cell, rc::Rc};

#[cfg(debug_assertions)]
thread_local! {pub static ISO_BOUNDS:Cell<Option<Bounds<Pixels>>>=const{Cell::new(None)};}
pub fn supported(k: usize) -> bool {
    matches!(
        k,
        1 | 2
            | 13
            | 15
            | 17
            | 22
            | 23
            | 27
            | 28
            | 29
            | 31
            | 34
            | 41
            | 47
            | 48
            | 54
            | 55
            | 58
            | 60
            | 64
            | 65
    )
}
pub fn slider(k: Setting, s: &Snapshot, cx: &mut Context<Deck>) -> Div {
    let key = k.key();
    let auto = match key {
        1 | 2 | 64 => Some(0),
        23 => Some(-1),
        _ => None,
    };
    let mut steps: Vec<_> = s.options[key]
        .iter()
        .copied()
        .enumerate()
        .filter(|(_, v)| Some(*v) != auto)
        .collect();
    steps.sort_by_key(|x| x.1);
    if steps.len() < 2 {
        return div();
    }
    let zoom = key == 22;
    let (current, lo, hi) = if zoom {
        s.zoom
    } else {
        (s.v[key], steps[0].1, steps.last().unwrap().1)
    };
    if lo >= hi {
        return div();
    }
    let value = if current == 0 && key == 1 {
        s.iso
    } else if current == 0 && key == 2 {
        s.us
    } else {
        current
    }
    .clamp(lo, hi);
    let log = key <= 2 || zoom;
    let ratio = if log {
        (value as f32 / lo as f32).ln() / (hi as f32 / lo as f32).ln()
    } else {
        (value - lo) as f32 / (hi - lo) as f32
    };
    let wheel = steps.clone();
    let send = move |v: i32| {
        if key <= 2 {
            key as i32 * 100000 + v.clamp(lo, hi)
        } else {
            key as i32 * 100 + steps.iter().min_by_key(|x| (x.1 - v).abs()).unwrap().0 as i32
        }
    };
    let track = Rc::new(Cell::new((0f32, 0f32)));
    let bounds = track.clone();
    let change = move |d: &mut Deck, x: Pixels, commit: bool| {
        let (left, width) = track.get();
        if width <= 0. {
            return;
        }
        let t = ((f32::from(x) - left) / width).clamp(0., 1.);
        let v = if log {
            lo as f32 * (hi as f32 / lo as f32).powf(t)
        } else {
            lo as f32 + t * (hi - lo) as f32
        };
        if zoom {
            d.drag = Some(2200);
            super::super::set_zoom(v / 1000., commit);
            return;
        }
        let cmd = send(v.round() as i32);
        if d.drag != Some(cmd) {
            d.drag = Some(cmd);
            d.send(cmd);
        }
    };
    let start = change.clone();
    let touch_change = change.clone();
    let deck = cx.weak_entity();
    let mut head = div()
        .flex()
        .items_center()
        .justify_between()
        .child(hint(k.title()));
    if let Some(a) = auto {
        if let Some(i) = s.options[key].iter().position(|v| *v == a) {
            let cmd = if key <= 2 {
                if key == 1 {100001} else {200000}
            } else {
                (key * 100 + i) as i32
            };
            head = head.child(
                button(21000 + key, "Auto", cx, move |d| d.send(cmd))
                    .text_color(rgb(if current == a { ACCENT } else { DIM })),
            );
        }
    }
    let readout = if zoom { format!("{:.2}×", value as f32 / 1000.) } else if auto == Some(current) && key > 2 {
        s.label(key, current)
    } else if key == 2 {
        format!("{} · {} µs", s.label(key, value), value)
    } else {
        s.label(key, value)
    };
    head = head.child(div().text_color(rgb(ACCENT)).child(readout));
    let bar = div()
        .id(("slider", key))
        .relative()
        .w_full()
        .h(px(TOUCH))
        .flex_shrink_0()
        .flex()
        .items_center()
        .child(
            canvas(
                move |b, _, _| {
                    #[cfg(debug_assertions)]
                    if key == 1 {
                        ISO_BOUNDS.with(|v| v.set(Some(b)));
                    }
                    bounds.set((b.origin.x.into(), b.size.width.into()))
                },
                move |b, _, window, _| {
                    let visible = b.intersect(&window.content_mask().bounds);
                    window.on_mouse_event(move |e: &TouchDragEvent, phase, window, cx| {
                        if phase != DispatchPhase::Bubble || !visible.contains(&e.start_position) {
                            return;
                        }
                        if e.phase == TouchPhase::Started {
                            window.prevent_default();
                        }
                        cx.stop_propagation();
                        let _ = deck.update(cx, |d, cx| {
                            if e.phase == TouchPhase::Started {
                                d.drag = None;
                            }
                            if e.phase != TouchPhase::Cancelled {
                                touch_change(d, e.position.x, e.phase == TouchPhase::Ended);
                            }
                            if matches!(e.phase, TouchPhase::Ended | TouchPhase::Cancelled) {
                                d.drag = None;
                            }
                            cx.notify();
                        });
                    });
                },
            )
            .absolute()
            .size_full(),
        )
        .child(
            div()
                .w_full()
                .h(px(TRACK))
                .bg(rgb(DIM))
                .rounded_full()
                .child(
                    div()
                        .h_full()
                        .w(relative(ratio))
                        .rounded_full()
                        .bg(rgb(ACCENT)),
                ),
        )
        .child(
            div()
                .absolute()
                .left(relative(ratio))
                .ml(px(-KNOB / 2.))
                .size(px(KNOB))
                .rounded_full()
                .bg(rgb(TEXT)),
        )
        .on_scroll(cx.listener(move |d, e: &ScrollEvent, _, cx| {
            let delta = e.delta.pixel_delta(px(TOUCH));
            let dy = f32::from(delta.y);
            let dx = f32::from(delta.x);
            let amount = if dx.abs() > dy.abs() { dx } else { dy };
            if amount == 0. {
                return;
            }
            let step = if amount > 0. { 1 } else { -1 };
            if zoom {
                super::super::set_zoom((value as f32 / 1000.) * 1.05f32.powi(step), true);
                cx.stop_propagation();
                return;
            }
            let cmd = if key <= 2 {
                key as i32 * 100000 + (value + step).clamp(lo, hi)
            } else {
                let ix = wheel.iter().position(|x| x.1 == value).unwrap_or(0) as i32;
                key as i32 * 100
                    + wheel[(ix + step).clamp(0, wheel.len() as i32 - 1) as usize].0 as i32
            };
            d.send(cmd);
            cx.stop_propagation();
        }))
        .on_mouse_down(
            MouseButton::Left,
            cx.listener(move |d, e: &MouseDownEvent, _, cx| {
                d.drag = None;
                start(d, e.position.x, false);
                cx.stop_propagation();
            }),
        )
        .on_mouse_move(cx.listener({
            let change=change.clone();
            move |d, e: &MouseMoveEvent, _, cx| {
            if d.drag.is_some_and(|c| {
                if key <= 2 {
                    c / 100000 == key as i32
                } else {
                    c / 100 == key as i32
                }
            }) && e.pressed_button == Some(MouseButton::Left)
            {
                change(d, e.position.x, false);
                cx.stop_propagation();
            }
        }}))
        .on_mouse_up(MouseButton::Left, cx.listener({
            let change = change.clone();
            move |d, e: &MouseUpEvent, _, _| {
                if zoom && d.drag == Some(2200) { change(d, e.position.x, true); }
                d.drag = None;
            }
        }))
        .on_mouse_up_out(MouseButton::Left, cx.listener(move |d, e: &MouseUpEvent, _, _| {
            if zoom && d.drag == Some(2200) { change(d, e.position.x, true); }
            d.drag = None;
        }));
    let mut bottom = div().flex().justify_between().items_center();
    if zoom {
        for (i, ratio) in [0.5f32, 1., 2., 5.].into_iter().enumerate() {
            if (lo..=hi).contains(&((ratio * 1000.) as i32)) {
                bottom = bottom.child(button(22200 + i, format!("{ratio}×"), cx, move |_| {
                    super::super::set_zoom(ratio, true);
                }));
            }
        }
    } else if key <= 2 {
        for delta in [-1, 1] {
            let cmd = key as i32 * 100000 + (value + delta).clamp(lo, hi);
            bottom = bottom.child(
                button(
                    22000 + key * 2 + (delta > 0) as usize,
                    if delta < 0 { "−1" } else { "+1" },
                    cx,
                    move |d| d.send(cmd),
                )
                .bg(rgba(GLASS)),
            );
            if delta < 0 {
                bottom = bottom.child(hint(format!("{} – {}", s.label(key, lo), s.label(key, hi))));
            }
        }
    } else {
        bottom = bottom
            .child(hint(s.label(key, lo)))
            .child(hint(s.label(key, hi)));
    }
    div()
        .flex()
        .flex_col()
        .flex_shrink_0()
        .px_3()
        .w_full()
        .child(head)
        .child(bar)
        .child(bottom)
}
