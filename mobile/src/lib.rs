#![cfg(target_os = "android")]
mod raw_bridge;
use gpui::{prelude::*, *};
use gpui_mobile::android::jni as platform;
use std::time::Duration;
use turtle_core::Phase;

fn exchange(command: i32) -> Result<u32, String> {
    platform::with_env(|env| {
        let activity = platform::activity(env)?;
        env.call_method(
            &activity,
            jni::jni_str!("exchange"),
            jni::jni_sig!("(I)I"),
            &[jni::JValue::Int(command)],
        )
        .and_then(|v| v.i())
        .map(|x| x as u32)
        .map_err(|e| e.to_string())
    })
}
fn focus_at(x: i32, y: i32, lock: bool) {
    let _ = platform::with_env(|env| {
        let activity = platform::activity(env)?;
        env.call_method(
            &activity,
            if lock { jni::jni_str!("focusAndExposureAt") } else { jni::jni_str!("focusAt") },
            jni::jni_sig!("(II)V"),
            &[jni::JValue::Int(x), jni::JValue::Int(y)],
        )
        .map(|_| ())
        .map_err(|e| e.to_string())
    });
}
fn set_zoom(ratio: f32, commit: bool) {
    let _ = platform::with_env(|env| {
        let activity = platform::activity(env)?;
        env.call_method(
            &activity,
            jni::jni_str!("setZoom"),
            jni::jni_sig!("(FZ)V"),
            &[jni::JValue::Float(ratio), jni::JValue::Bool(commit)],
        )
        .map(|_| ())
        .map_err(|e| e.to_string())
    });
}
fn snapshot() -> String {
    platform::with_env(|env| {
        let activity = platform::activity(env)?;
        let result = env
            .call_method(
                &activity,
                jni::jni_str!("snapshot"),
                jni::jni_sig!("()Ljava/lang/String;"),
                &[],
            )
            .and_then(|v| v.l())
            .map_err(|e| e.to_string())?;
        let text = platform::get_string(env, &result);
        env.delete_local_ref(result);
        Ok(text)
    })
    .unwrap_or_default()
}
mod ui;
use ui::Deck;
#[no_mangle]
fn android_main(app: android_activity::AndroidApp) {
    platform::install_panic_hook();
    platform::init_platform(&app);
    let Some(shared) = platform::shared_platform() else {
        return;
    };
    Application::with_platform(shared.into_rc()).run(|cx| {
        if let Some(win) = platform::platform().and_then(|p| p.primary_window()) {
            win.set_transparent(true);
        }
        let opening = cx.open_window(WindowOptions::default(), |_, cx| {
            cx.new(|cx| {
                cx.spawn(async move |entity, cx| {
                    let mut live = false;
                    let mut next_snapshot = Duration::ZERO;
                    loop {
                        cx.background_executor()
                            .timer(Duration::from_millis(if live { 20 } else { 100 }))
                            .await;
                        if entity
                            .update(cx, |this: &mut Deck, cx| {
                                let now = this.clock.elapsed();
                                if now >= next_snapshot {
                                    next_snapshot = now + Duration::from_millis(95);
                                    let next = snapshot();
                                    if next != this.data || (live && now.as_secs() != this.tick) {
                                        this.tick = now.as_secs();
                                        this.data = next;
                                        cx.notify();
                                    }
                                }
                                live = matches!(this.engine.phase, Phase::Raw | Phase::Recording);
                                let amplitude = if live { exchange(-16).unwrap_or(0) } else { 0 };
                                let scale = |peak: u32| ((1. + (peak.max(1) as f32 / 32768.).log10() / 3.)
                                    .clamp(0., 1.) * 14.).ceil() as u8;
                                let bars = [scale(amplitude & 32767), scale((amplitude >> 15) & 32767), ((amplitude >> 30) & 1) as u8];
                                if bars != this.bars {
                                    this.bars = bars;
                                    cx.notify();
                                }
                            })
                            .is_err()
                        {
                            break;
                        }
                    }
                })
                .detach();
                Deck::new()
            })
        });
        cx.spawn(async move |_| {
            opening.await.expect("open TurtleCam");
        })
        .detach();
        cx.activate(true);
    });
}
