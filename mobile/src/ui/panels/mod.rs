mod assist;
mod audio;
mod codec;
mod color;
mod focus;
mod fps;
mod general;
mod histogram;
mod info;
mod iso;
mod lens;
mod lut;
mod mode;
mod preview;
mod rate;
mod resolution;
mod shutter;
mod wb;
use super::settings::Setting;
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Panel {
    Mode,
    Lens,
    Resolution,
    Fps,
    Codec,
    Rate,
    Color,
    Lut,
    Assist,
    Preview,
    Histogram,
    Shutter,
    Iso,
    Focus,
    Wb,
    Audio,
    General,
    Info,
}
impl Panel {
    pub fn items(self) -> &'static [Setting] {
        match self {
            Self::Mode => mode::ITEMS,
            Self::Lens => lens::ITEMS,
            Self::Resolution => resolution::ITEMS,
            Self::Fps => fps::ITEMS,
            Self::Codec => codec::ITEMS,
            Self::Rate => rate::ITEMS,
            Self::Color => color::ITEMS,
            Self::Lut => lut::ITEMS,
            Self::Assist => assist::ITEMS,
            Self::Preview => preview::ITEMS,
            Self::Histogram => histogram::ITEMS,
            Self::Shutter => shutter::ITEMS,
            Self::Iso => iso::ITEMS,
            Self::Focus => focus::ITEMS,
            Self::Wb => wb::ITEMS,
            Self::Audio => audio::ITEMS,
            Self::General => general::ITEMS,
            Self::Info => info::ITEMS,
        }
    }
    pub fn title(self) -> &'static str {
        match self {
            Self::Mode => "Mode",
            Self::Lens => "Lens",
            Self::Resolution => "Resolution",
            Self::Fps => "Frame rate",
            Self::Codec => "Codec",
            Self::Rate => "Bitrate",
            Self::Color => "Color",
            Self::Lut => "LUT",
            Self::Assist => "Exposure assist",
            Self::Preview => "Preview",
            Self::Histogram => "Histogram",
            Self::Shutter => "Shutter",
            Self::Iso => "ISO",
            Self::Focus => "Focus",
            Self::Wb => "White balance",
            Self::Audio => "Audio",
            Self::General => "General Settings",
            Self::Info => "TurtleCam",
        }
    }
}
