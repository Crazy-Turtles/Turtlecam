//! Scene reflectance to normalized transfer codes. IDs mirror android/Profile.java.
//! The PQ convention maps unit reflectance to 1000 nits. See COLOR.md.
pub fn encode(id: i32, x: f64) -> Option<f64> {
    if !x.is_finite() {
        return None;
    }
    let x = x.max(0.0);
    let y = x / 0.9;
    Some(match id {
        0 => {
            (if x < 0.01125 {
                95. + x * (171.21029469 - 95.) / 0.01125
            } else {
                420. + 261.5 * ((x + 0.01) / 0.19).log10()
            }) / 1023.
        }
        1 => {
            if x <= 1. / 12. {
                (3. * x).sqrt()
            } else {
                0.17883277 * (12. * x - 0.28466892).ln() + 0.55991073
            }
        }
        2 => {
            let v = (x * 0.1).min(1.).powf(2610. / 16384.);
            ((3424. / 4096. + 2413. / 128. * v) / (1. + 2392. / 128. * v)).powf(2523. / 32.)
        }
        3 => {
            if x < 0.018 {
                4.5 * x
            } else {
                1.099 * x.powf(0.45) - 0.099
            }
        }
        4 => x,
        5 => {
            if x > 0.010591 {
                0.247190 * (5.555556 * x + 0.052272).log10() + 0.385537
            } else {
                5.367655 * x + 0.092809
            }
        }
        6 => {
            if x >= 0.01 {
                0.08550479 * (x + 0.00964052).log2() + 0.69336945
            } else {
                47.28711236 * (x + 0.05641088).powi(2)
            }
        }
        7 => {
            if x <= 0.0078125 {
                10.5402377416545 * x + 0.0729055341958355
            } else {
                (x.log2() + 9.72) / 17.52
            }
        }
        8 => {
            if x <= 0.00262409 {
                10.44426855 * x
            } else {
                ((x + 0.0075).log2() + 7.) * 0.07329248
            }
        }
        9 => (95. + 928. * ((x * (262128. / 117.45) + 64.).log2() - 6.) / 14.) / 1023.,
        10 => {
            if x <= 0.0031308 {
                12.92 * x
            } else {
                1.055 * x.powf(1. / 2.4) - 0.055
            }
        }
        11 => x.powf(1. / 2.2),
        12 => x.powf(1. / 2.4),
        13 => {
            if x < 0.01 {
                5.6 * x + 0.125
            } else {
                0.241514 * (x + 0.00873).log10() + 0.598206
            }
        }
        14 => 0.224282 * (155.975327 * (x + 0.01) + 1.).log10(),
        15 => {
            if x < 0.00089 {
                8.735631 * x + 0.092864
            } else {
                0.344676 * (0.555556 * x + 0.009468).log10() + 0.790453
            }
        }
        16 => {
            if x < 0.000889 {
                8.799461 * x + 0.092864
            } else {
                0.245281 * (5.555556 * x + 0.064829).log10() + 0.384316
            }
        }
        17 => (64. + 876. * (0.24136077 * (1. + 87.09937546 * y).log10() + 0.092864125)) / 1023.,
        18 => {
            if y < 0.014 {
                1.9754798 * y + 0.12512219
            } else {
                0.36726845 * (1. + 14.98325 * y).log10() + 0.12240537
            }
        }
        19 => {
            if x < 0.005 {
                8.2836059324 * x + 0.0924657534
            } else {
                0.08692876065 * (x + 0.00549407243).ln() + 0.5300133392
            }
        }
        20 => x.powf(1. / 2.6),
        // https://docs.acescentral.com/encodings/acescc/ section 4
        21 => {
            ((if x < 1. / 32768. {
                1. / 65536. + x * 0.5
            } else {
                x
            })
            .log2()
                + 9.72)
                / 17.52
        }
        // Kodak Cineon, reference black 95 and white 685. https://www.dotcsw.com/doc/cineon1.pdf
        22 => {
            let black = 10_f64.powf(-590. / 300.);
            (685. + 300. * (black + x * (1. - black)).log10()) / 1023.
        }
        // Khronos Data Format 1.4 section 13.14, reflectance to IRE to 10-bit legal code.
        // https://registry.khronos.org/DataFormat/specs/1.4/dataformat.1.4.pdf
        23 => (64. + 876. * (0.432699 * (155. * y / 219. + 0.037584).log10() + 0.646596)) / 1023.,
        _ => return None,
    })
}
pub fn table(id: i32, bytes: &mut [u8]) -> bool {
    if !matches!(bytes.len(), 16384 | 65536) {
        return false;
    }
    let last = bytes.len() / 4 - 1;
    for (i, entry) in bytes.as_chunks_mut::<4>().0.iter_mut().enumerate() {
        let Some(value) = encode(id, 16. * (i as f64 / last as f64).powi(4)) else {
            return false;
        };
        entry.copy_from_slice(&(value as f32).to_ne_bytes());
    }
    true
}

#[test]
fn interpolation_budget() {
    for id in 0..24 {
        for n in [4096, 16384] {
            let mut bytes = vec![0u8; 4 * n];
            assert!(table(id, &mut bytes));
            let sample =
                |i: usize| f32::from_ne_bytes(bytes[4 * i..4 * i + 4].try_into().unwrap()) as f64;
            for i in 0..n - 1 {
                let x = 16. * ((i as f64 + 0.5) / (n - 1) as f64).powi(4);
                let err = (encode(id, x).unwrap() - (sample(i) + sample(i + 1)) / 2.).abs();
                assert!(err < 1. / 1023., "id {id} at {x} error {err}");
            }
        }
    }
}

#[test]
fn cineon_and_slog2_reference_codes() {
    let code = |id, x| (encode(id, x).unwrap() * 1023.).round() as i32;
    assert_eq!(code(22, 0.), 95);
    assert_eq!(code(22, 1.), 685);
    assert_eq!(code(23, 0.), 90);
    assert_eq!(code(23, 0.18), 347);
}
