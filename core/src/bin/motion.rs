//! Offline stabilization transforms from a TurtleCam motion log.
//! stdin is whitespace-separated sensor_ns exposure_ns skew_ns, one frame per row.
use std::{
    env,
    fs::File,
    io::{self, BufRead, BufReader},
};
type Axis = [f64; 3];
type Sample = (i64, Axis);
fn read(path: &str) -> Result<Vec<Sample>, Box<dyn std::error::Error>> {
    let mut samples = Vec::new();
    for (index, line) in BufReader::new(File::open(path)?)
        .lines()
        .enumerate()
        .skip(1)
    {
        let row = index + 1;
        let line = line?;
        let mut parts = line.split(',');
        let time: i64 = parts
            .next()
            .unwrap_or_default()
            .parse()
            .map_err(|_| format!("motion row {row}: invalid timestamp"))?;
        if parts.next() != Some("4") {
            continue;
        }
        let mut gyro = [0.0_f64; 3];
        for (axis, x) in gyro.iter_mut().enumerate() {
            *x = parts
                .next()
                .unwrap_or_default()
                .parse()
                .map_err(|_| format!("motion row {row}: invalid gyro axis {axis}"))?;
            if !x.is_finite() {
                return Err(format!("motion row {row}: nonfinite gyro axis {axis}").into());
            }
        }
        if let Some(&(last, _)) = samples.last() {
            if time <= last || time.abs_diff(last) > 100_000_000 {
                return Err(format!("motion row {row}: gyro clock gap").into());
            }
        }
        samples.push((time, gyro));
    }
    if samples.len() < 2 {
        return Err("missing gyro".into());
    }
    Ok(samples)
}
fn pose(data: &[Sample], t: i64) -> Result<Axis, &'static str> {
    let i = data.partition_point(|&(stamp, _)| stamp < t);
    if i == data.len() || t < data[0].0 {
        return Err("frame outside gyro clock");
    }
    if i == 0 {
        return Ok(data[0].1);
    }
    let (a, x) = data[i - 1];
    let (b, y) = data[i];
    Ok(std::array::from_fn(|j| {
        x[j] + (y[j] - x[j]) * (t - a) as f64 / (b - a) as f64
    }))
}
fn main() -> Result<(), Box<dyn std::error::Error>> {
    let mut args = env::args().skip(1);
    let mut data = read(&args.next().ok_or("motion.csv")?)?;
    let tau: f64 = args.next().ok_or("smoothing seconds")?.parse()?;
    if !(0.0..=10.0).contains(&tau) {
        return Err("invalid smoothing".into());
    }
    let mut bias = [0.0; 3];
    if let Some(path) = args.next() {
        let still = read(&path)?;
        let n = still.len() as f64;
        let span = (still.last().unwrap().0 - still[0].0) as f64 / 1e9;
        if span < 2.0 {
            return Err("need two stationary seconds".into());
        }
        for (j, b) in bias.iter_mut().enumerate() {
            *b = still.iter().map(|v| v.1[j]).sum::<f64>() / n;
            let noise = (still.iter().map(|v| (v.1[j] - *b).powi(2)).sum::<f64>() / n).sqrt();
            if b.abs() > 0.06 || noise > 0.015 {
                return Err("calibration moved".into());
            }
            eprintln!("axis={j} bias={b} rms={noise} Hz={}", (n - 1.0) / span);
        }
    }
    let mut total = [0.0; 3];
    let mut prev = data[0];
    for sample in &mut data {
        let dt = (sample.0 - prev.0) as f64 / 1e9;
        for j in 0..3 {
            total[j] += dt * ((prev.1[j] + sample.1[j]) * 0.5 - bias[j]);
        }
        prev = *sample;
        sample.1 = total;
    }
    let mut reference = None;
    for line in io::stdin().lock().lines() {
        let v = line?
            .split_whitespace()
            .map(str::parse::<i64>)
            .collect::<Result<Vec<_>, _>>()?;
        if v.len() != 3 || v[1] < 0 || v[2] < 0 {
            return Err("frame timing".into());
        }
        let t = v[0] + v[1] / 2;
        let mid = t + v[2] / 2;
        let current = pose(&data, mid)?;
        let (last, mut target) = reference.unwrap_or((mid, current));
        if last > mid {
            return Err("backward frames".into());
        }
        let alpha = if tau == 0.0 {
            1.0
        } else {
            1.0 - (-(mid - last) as f64 / (tau * 1e9)).exp()
        };
        for j in 0..3 {
            target[j] += alpha * (current[j] - target[j]);
        }
        reference = Some((mid, target));
        for stamp in [t, mid, t + v[2]] {
            let local = pose(&data, stamp)?;
            for j in 0..3 {
                print!("{} ", target[j] - local[j]);
            }
        }
        println!();
    }
    Ok(())
}
