use std::{
    fs::File,
    io::{self, BufReader, BufWriter, Seek, Write},
};
use turtle_core::raw;
enum Output {
    Index,
    Recover(Box<dyn Write>),
    Bayer(Box<dyn Write>),
}
fn main() -> io::Result<()> {
    let mut args = std::env::args().skip(1);
    let mut src = BufReader::new(File::open(
        args.next()
            .expect("traw INPUT [RECOVERED | --bayer16 OUTPUT | --frame-stream | --index]"),
    )?);
    let mut dst = match args.next() {
        Some(flag) if flag == "--bayer16" => {
            let dest = args.next().ok_or(io::ErrorKind::InvalidInput)?;
            Some(Output::Bayer(if dest == "-" {
                Box::new(BufWriter::new(io::stdout()))
            } else {
                Box::new(BufWriter::new(File::create_new(dest)?))
            }))
        }
        Some(flag) if flag == "--frame-stream" => {
            Some(Output::Recover(Box::new(BufWriter::new(io::stdout()))))
        }
        Some(flag) if flag == "--index" => Some(Output::Index),
        Some(path) => Some(Output::Recover(Box::new(BufWriter::new(File::create_new(
            path,
        )?)))),
        None => None,
    };
    let limit = args
        .next()
        .map(|s| s.parse::<usize>().map_err(|_| io::ErrorKind::InvalidInput))
        .transpose()?;
    let mut first = 0;
    let mut dimensions = None;
    let mut last = None;
    let mut count = 0;
    let mut gap = 0;
    loop {
        let offset = src.stream_position()?;
        let f = match raw::read(&mut src) {
            Ok(None) => break,
            Ok(Some(f)) => f,
            Err(e) => {
                eprintln!("Stopped after {count} verified frames");
                return Err(e);
            }
        };
        let size = (f.width, f.height);
        if dimensions.get_or_insert(size) != &size {
            return Err(io::ErrorKind::InvalidData.into());
        }
        if let Some(t) = last {
            if f.timestamp_ns <= t {
                return Err(io::ErrorKind::InvalidData.into());
            }
            gap = gap.max(f.timestamp_ns - t)
        } else {
            first = f.timestamp_ns;
            eprintln!("{} x {}", f.width, f.height)
        }
        if let Some(Output::Bayer(out)) = dst.as_mut() {
            out.write_all(&f.data)?;
        }
        if let Some(Output::Recover(out)) = dst.as_mut() {
            raw::append(
                out,
                f.width,
                f.height,
                f.width as usize * 2,
                f.timestamp_ns,
                &f.data,
            )?
        }
        if matches!(dst, Some(Output::Index)) {
            println!(
                "{count},{offset},{},{},{},{}",
                src.stream_position()? - offset,
                f.timestamp_ns,
                f.width,
                f.height
            );
        }
        count += 1;
        last = Some(f.timestamp_ns);
        if limit.is_some_and(|max| count >= max) {
            break;
        }
    }
    match dst.as_mut() {
        Some(Output::Recover(out)) => out.flush()?,
        Some(Output::Bayer(out)) => out.flush()?,
        Some(Output::Index) | None => (),
    }
    if let Some(end) = last.filter(|&end| end > first) {
        eprintln!(
            "Mean cadence {:.4} fps",
            (count - 1) as f64 * 1e9 / (end - first) as f64
        );
    }
    eprintln!("{count} verified frames, maximum gap {gap} ns");
    if count == 0 {
        return Err(io::ErrorKind::UnexpectedEof.into());
    }
    Ok(())
}
