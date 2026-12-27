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
