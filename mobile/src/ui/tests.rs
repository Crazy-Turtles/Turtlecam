mod panels;
mod settings;
mod state;
use settings::Setting;
use state::Snapshot;
#[test]
fn settings_have_panels_and_reasons() {
    let s = Snapshot::parse("257");
    for &k in Setting::ALL {
        assert!(k.panel().items().contains(&k), "{k:?}");
        assert!(!k.title().is_empty());
        assert!(!k.enabled(&s).unwrap_err().is_empty(), "{k:?}");
    }
}
#[test]
fn snapshot_tracks_java_mode_and_rate() {
    let s=Snapshot::parse("257;200;16667;0;0;50;3200;100;30000;0;0;0;45;0;;0;0;0;0;0;72,5,0,1,2,3,4,5;73,0,0,1;66,0,1,2,0;13,150,80,150;-4,240,128,1,1;");
    assert_eq!(s.value(72), "Direct Log Video");
    assert_eq!(s.value(13), "CQ");
    assert_eq!(s.clipping(), "Clip off");
    assert!(s.locked);
    assert!(Setting::Bitrate.enabled(&s).is_err());
}

#[test]
fn live_settings_preserve_recording_configuration() {
    let mut s = Snapshot::parse("264");
    s.v[72] = 5;
    s.v[44] = 1;
    for key in [1, 2, 11, 21, 22, 23, 24, 43, 46, 55, 64, 71, 72, 73] {
        s.options[key] = vec![0, 1];
    }
    for k in [Setting::Iso, Setting::Shutter, Setting::Focus, Setting::Torch, Setting::Lut, Setting::Kelvin] {
        assert!(k.enabled(&s).is_ok(), "{k:?}");
    }
    for k in [Setting::Zoom, Setting::Fps, Setting::DirectSize, Setting::Transfer, Setting::Space, Setting::Mode] {
        assert!(k.enabled(&s).is_err(), "{k:?}");
    }
    s.v[56] = 1;
    assert!(Setting::Lut.enabled(&s).is_err());
    s.status = 259;
    s.v[72] = 0;
    assert!(Setting::Zoom.enabled(&s).is_ok());
}

#[test]
fn output_preview_is_independent_of_camera_mode() {
    let base = "257;400;16666;400;16666;50;3200;100;30000;0;0;0;45;0;;0;0;0;0;0;72,5,0,1,2,3,4,5;";
    assert!(!Snapshot::parse(base).output_preview);
    let s = Snapshot::parse(&format!("{base}-14,1;"));
    assert!(s.output_preview);
    assert_eq!(s.manual_iso, 400);
    assert_eq!(s.v[72], 5);
}
