use jni_legacy::{
    objects::{JByteBuffer, JClass, JString},
    JNIEnv,
};
use std::{fs::File, os::fd::BorrowedFd};
#[no_mangle]
extern "system" fn Java_dev_turtle_cam_Capture_appendRaw(
    env: JNIEnv,
    _class: JClass,
    fd: i32,
    buffer: JByteBuffer,
    width: i32,
    height: i32,
    stride: i32,
    timestamp: i64,
    packed: u8,
    half: u8,
    compress: u8,
) -> u8 {
    if fd < 0 || width <= 0 || height <= 0 || stride <= 0 || timestamp < 0 {
        return 0;
    }
    let (Ok(ptr), Ok(len)) = (
        env.get_direct_buffer_address(&buffer),
        env.get_direct_buffer_capacity(&buffer),
    ) else {
        return 0;
    };
    if ptr.is_null() || len > isize::MAX as usize {
        return 0;
    }
    // Java holds the Image and descriptor open on the same thread for this call.
    // The slice never escapes, and only the duplicated file descriptor is owned.
    let Ok(owned) = unsafe { BorrowedFd::borrow_raw(fd) }.try_clone_to_owned() else {
        return 0;
    };
    let mut file = File::from(owned);
    use std::io::Seek;
    let Ok(start) = file.stream_position() else {
        return 0;
    };
    let bytes = unsafe { std::slice::from_raw_parts(ptr, len) };
    if half != 0 {
        thread_local! { static BIN:std::cell::RefCell<Vec<u8>>=const{std::cell::RefCell::new(Vec::new())}; }
        return BIN.with(|b| {
            let mut out = b.borrow_mut();
            if turtle_core::raw::half_bayer(
                bytes,
                width as u32,
                height as u32,
                stride as usize,
                packed != 0,
                &mut out,
            )
            .is_err()
            {
                return 0;
            }
            let result = if compress != 0 && packed != 0 {
                turtle_core::raw::write_lossless(
                    &mut file,
                    width as u32 / 2,
                    height as u32 / 2,
                    out.len() / (height as usize / 2),
                    timestamp as u64,
                    &out,
                )
            } else {
                turtle_core::raw::write_frame(
                    &mut file,
                    width as u32 / 2,
                    height as u32 / 2,
                    out.len() / (height as usize / 2),
                    timestamp as u64,
                    &out,
                    packed != 0,
                )
            };
            if result.is_err() {
                let _ = file.set_len(start);
                return 0;
            }
            1
        });
    }
    let result = if compress != 0 && packed != 0 {
        turtle_core::raw::write_lossless(
            &mut file,
            width as u32,
            height as u32,
            stride as usize,
            timestamp as u64,
            bytes,
        )
    } else {
        turtle_core::raw::write_frame(
            &mut file,
            width as u32,
            height as u32,
            stride as usize,
            timestamp as u64,
            bytes,
            packed != 0,
        )
    };
    if result.is_err() {
        let _ = file.set_len(start);
        return 0;
    }
    1
}
/// Decode exactly one CRC checked Bayer image. The cloned fd shares the caller's offset.
#[no_mangle]
extern "system" fn Java_dev_turtle_cam_ClipDng_nextFrame(
    env: JNIEnv,
    _class: JClass,
    fd: i32,
    buffer: JByteBuffer,
) -> i64 {
    if fd < 0 {
        return -1;
    }
    // A ParcelFileDescriptor remains open for the entire synchronous call.
    let Ok(handle) = unsafe { BorrowedFd::borrow_raw(fd) }.try_clone_to_owned() else {
        return -1;
    };
    let (Ok(ptr), Ok(capacity)) = (
        env.get_direct_buffer_address(&buffer),
        env.get_direct_buffer_capacity(&buffer),
    ) else {
        return -1;
    };
    match turtle_core::raw::read(File::from(handle)) {
        Ok(None) => 0,
        Ok(Some(frame)) if !ptr.is_null() && capacity == frame.data.len() => {
            // The caller owns a direct, writable buffer pinned for this call.
            unsafe { std::ptr::copy_nonoverlapping(frame.data.as_ptr(), ptr, capacity) };
            frame.timestamp_ns as i64
        }
        _ => -1,
    }
}

#[no_mangle]
extern "system" fn Java_dev_turtle_cam_RawCheck_verifyCompressed(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
) -> i64 {
    let Ok(path) = env.get_string(&path) else {
        return -1;
    };
    let path: String = path.into();
    let Ok(file) = File::open(path) else {
        return -1;
    };
    let mut input = std::io::BufReader::new(file);
    let mut count = 0i64;
    let mut last = 0;
    let mut max_gap = 0;
    loop {
        match turtle_core::raw::verify(&mut input) {
            Ok(Some(f)) if f.timestamp_ns > last => {
                if last != 0 {
                    max_gap = max_gap.max(f.timestamp_ns - last);
                }
                last = f.timestamp_ns;
                count += 1;
            }
            Ok(None) => {
                return if count > 0 && max_gap <= u32::MAX as u64 {
                    (count << 32) | max_gap as i64
                } else {
                    -1
                }
            }
            _ => return -1,
        }
    }
}
#[no_mangle]
extern "system" fn Java_dev_turtle_cam_RawWriter_encode(
    env: JNIEnv,
    _class: JClass,
    source: JByteBuffer,
    target: JByteBuffer,
    width: i32,
    height: i32,
    stride: i32,
    timestamp: i64,
    half: u8,
    quarter: u8,
    compress: u8,
) -> i32 {
    if width <= 0 || height <= 0 || stride <= 0 || timestamp < 0 {
        return -1;
    }
    let (Ok(src), Ok(n), Ok(dst), Ok(cap)) = (
        env.get_direct_buffer_address(&source),
        env.get_direct_buffer_capacity(&source),
        env.get_direct_buffer_address(&target),
        env.get_direct_buffer_capacity(&target),
    ) else {
        return -1;
    };
    if src.is_null() || dst.is_null() || n > isize::MAX as usize || cap > isize::MAX as usize {
        return -1;
    }
    // The caller supplies separate direct buffers whose ownership remains with the task.
    let bytes = unsafe { std::slice::from_raw_parts(src, n) };
    let output = unsafe { std::slice::from_raw_parts_mut(dst, cap) };
    let mut cursor = std::io::Cursor::new(output);
    let result = if half != 0 || quarter != 0 {
        let mut binned = Vec::new();
        if turtle_core::raw::half_bayer(
            bytes,
            width as u32,
            height as u32,
            stride as usize,
            true,
            &mut binned,
        )
        .is_err()
        {
            return -1;
        }
        let mut scaled_w = width as u32 / 2;
        let mut scaled_h = height as u32 / 2;
        if quarter != 0 {
            let mut reduced = Vec::new();
            if turtle_core::raw::half_bayer(
                &binned,
                scaled_w,
                scaled_h,
                binned.len() / scaled_h as usize,
                true,
                &mut reduced,
            )
            .is_err()
            {
                return -1;
            }
            binned = reduced;
            scaled_w /= 2;
            scaled_h /= 2;
        }
        let row = binned.len() / scaled_h as usize;
        if compress != 0 {
            turtle_core::raw::write_lossless(
                &mut cursor,
                scaled_w,
                scaled_h,
                row,
                timestamp as u64,
                &binned,
            )
        } else {
            turtle_core::raw::write_frame(
                &mut cursor,
                scaled_w,
                scaled_h,
                row,
                timestamp as u64,
                &binned,
                true,
            )
        }
    } else if compress != 0 {
        turtle_core::raw::write_lossless(
            &mut cursor,
            width as u32,
            height as u32,
            stride as usize,
            timestamp as u64,
            bytes,
        )
    } else {
        turtle_core::raw::write_frame(
            &mut cursor,
            width as u32,
            height as u32,
            stride as usize,
            timestamp as u64,
            bytes,
            true,
        )
    };
    if result.is_err() {
        return -1;
    }
    cursor.position() as i32
}

#[no_mangle]
extern "system" fn Java_dev_turtle_cam_Capture_meterBayer(
    env: JNIEnv,
    _class: JClass,
    src: JByteBuffer,
    dst: JByteBuffer,
    w: i32,
    h: i32,
    pitch: i32,
    packed: u8,
    phase: i32,
    white: i32,
    a: i32,
    b: i32,
    c: i32,
    d: i32,
) -> u8 {
    let (Ok(p), Ok(n), Ok(q), Ok(m)) = (
        env.get_direct_buffer_address(&src),
        env.get_direct_buffer_capacity(&src),
        env.get_direct_buffer_address(&dst),
        env.get_direct_buffer_capacity(&dst),
    ) else {
        return 0;
    };
    if p.is_null()
        || q.is_null()
        || n > isize::MAX as usize
        || m > isize::MAX as usize
        || ((p as usize) < (q as usize).saturating_add(m)
            && (q as usize) < (p as usize).saturating_add(n))
    {
        return 0;
    }
    // Both direct buffers are owned by the capture callback until JNI returns.
    unsafe {
        turtle_core::raw::meter_bayer(
            std::slice::from_raw_parts(p, n),
            [w as usize, h as usize, pitch as usize],
            packed != 0,
            phase as u8,
            white as u32,
            [a as u32, b as u32, c as u32, d as u32],
            std::slice::from_raw_parts_mut(q, m),
        ) as u8
    }
}

#[no_mangle]
extern "system" fn Java_dev_turtle_cam_Capture_adjustExposure(
    _env: JNIEnv, _class: JClass, value: i32, luma: f32, ev: f32, elapsed_ms: i32,
) -> i32 {
    turtle_core::priority_exposure(value,luma,ev,elapsed_ms)
}

#[no_mangle]
extern "system" fn Java_dev_turtle_cam_RawEncoder_curveTable(
    env: JNIEnv, _class:JClass, curve:i32, data:JByteBuffer,
) -> u8 {
    let (Ok(ptr),Ok(size))=(env.get_direct_buffer_address(&data),env.get_direct_buffer_capacity(&data)) else{return 0;};
    if ptr.is_null() || !matches!(size,16384|65536){return 0;}
    // The newly allocated direct buffer stays exclusively owned by the GL thread.
    turtle_core::transfer::table(curve,unsafe{std::slice::from_raw_parts_mut(ptr,size)}) as u8
}

#[no_mangle]
extern "system" fn Java_dev_turtle_cam_MotionCrop_integrate(
 env:JNIEnv,_class:JClass,data:JByteBuffer,count:i32,smoothing:f32,pan:i32
){
 let (Ok(ptr),Ok(size))=(env.get_direct_buffer_address(&data),env.get_direct_buffer_capacity(&data)) else{return;};
 if ptr.is_null() || !(0..=128).contains(&count) || size<16*(1+count as usize) || ptr.align_offset(4)!=0{return;}
 // The renderer owns the direct scratch space for this synchronous call.
 unsafe{
 let state=&mut *ptr.cast::<[f32;3]>();
 let rows=std::slice::from_raw_parts(ptr.add(16).cast::<[f32;4]>(),count as usize);
 turtle_core::gyro_step(state,rows,smoothing,pan);
 }
}
