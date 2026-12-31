# TurtleCam Bug Report

## Critical Issues

### 1. **Potential Integer Overflow in RAW Frame Size Calculation**
**File:** `core/src/raw.rs`, lines 42-45  
**Severity:** HIGH  
**Issue:** When calculating frame end position, the code performs sequential checked operations but doesn't validate the final result against the data buffer length before it's used.

```rust
let end = stride
    .checked_mul(h as usize - 1)
    .and_then(|x| x.checked_add(row))
    .ok_or_else(invalid)?;
if stride < row || end > data.len() {
    return Err(invalid());
}
```

**Problem:** While `h as usize - 1` is safe when `h >= 1`, there's an implicit assumption that `h > 0`. The `layout()` function checks `n != 0` but this doesn't guarantee `h != 0` individually. If height is 0, this causes subtraction underflow on a cast.

**Risk:** Potential panic or undefined behavior with malformed RAW headers.

---

### 2. **Unsafe Chunk Iteration Without Bounds Check**
**File:** `core/src/raw.rs`, line 264  
**Severity:** HIGH  
**Issue:** The `as_chunks::<4>().0` iterator assumes the slice is properly aligned without verification.

```rust
for (g, l) in high.as_chunks::<4>().0.iter().zip(low) {
    data.extend_from_slice(g);
    data.push(*l);
}
```

**Problem:** If `high.len() % 4 != 0`, the last incomplete chunk is silently dropped. The `split.len()` check at line 255 only validates it equals the expected size, not that it's properly aligned for the chunking operation.

**Risk:** Silent data corruption when processing certain RAW frame sizes.

---

### 3. **Race Condition in Remote Capture Token Validation**
**File:** `remote_capture.py`, lines 111-113  
**Severity:** MEDIUM  
**Issue:** HMAC comparison happens before kind/stem validation, but the token is compared with `hmac.compare_digest()` after potentially accessing untrusted input.

```python
if not hmac.compare_digest(token, self.server.token) or kind not in ("RAW","PCM","META","MOTION") or not re.fullmatch(r"TurtleCam_\d+", stem):
    self.connection.sendall(b"\x00")
    return
```

**Problem:** While the logic is correct, the short-circuit evaluation means invalid tokens trigger the same response as invalid kinds. This is timing-safe but could mask debugging issues. More importantly, `stem` is used directly in file operations at line 116 without additional sanitization beyond regex.

**Risk:** Potential path traversal if regex is bypassed, or confusion in error reporting.

---

### 4. **CRC32 Validation Weakness**
**File:** `core/src/raw.rs`, lines 54-66  
**Severity:** MEDIUM  
**Issue:** CRC32 is used for frame validation, but it's not cryptographically secure.

```rust
let mut crc = crc32fast::Hasher::new();
crc.update(&header);
// ...
out.write_all(&crc.finalize().to_le_bytes())
```

**Problem:** While CRC32 catches random corruption, it's not designed to catch intentional tampering. An attacker could craft valid CRC32 collisions.

**Risk:** In remote capture scenarios, corrupted or malicious frames might appear valid.

---

### 5. **Incomplete State Machine Transition**
**File:** `core/src/lib.rs`, lines 84-86  
**Severity:** MEDIUM  
**Issue:** In the `Engine::observe()` method, `started_ms` is only cleared when phase is not `Saving`, but transitions to states like `Error` might preserve stale timing data.

```rust
if self.phase == Recording {
    self.started_ms = Some(now_ms)
} else if self.phase != Saving {
    self.started_ms = None
}
```

**Problem:** If a transition occurs: `Recording` → `Error` → `Denied` → `Opening`, the `started_ms` is cleared at each step except `Saving`. However, if the app crashes or state becomes inconsistent, `elapsed()` could return garbage values.

**Risk:** Incorrect elapsed time reporting after error conditions.

---

## Important Issues

### 6. **Missing Validation of Stream Parameters**
**File:** `core/src/profile.rs`, lines 10-14  
**Severity:** MEDIUM  
**Issue:** The `bytes_per_second()` function performs checked arithmetic but doesn't validate input ranges.

```rust
pub fn bytes_per_second(self) -> Option<u64> {
    let bytes = u64::from(self.row_bytes)
        .checked_mul(self.rows.into())?
        .checked_mul(self.fps.into())?;
    (bytes > 0).then_some(bytes)
}
```

**Problem:** `row_bytes`, `rows`, and `fps` can be 0, which is silently handled but represents an invalid stream. The function returns `None` for `0 * 0 * 0`, but this should probably return an error or be caught earlier.

**Risk:** Silent failures in stream validation logic.

---

### 7. **Unsafe String Parsing in Motion Utility**
**File:** `core/src/bin/motion.rs`, lines 15-23  
**Severity:** MEDIUM  
**Issue:** The motion log parser uses `.parse()` without proper error context.

```rust
let mut parts = line.split(',');
let time: i64 = parts.next().ok_or("timestamp")?.parse()?;
// ...
let mut gyro = [0.0_f64; 3];
for x in &mut gyro {
    *x = parts.next().ok_or("gyro")?.parse()?;
    if !x.is_finite() {
        return Err("invalid rate".into());
    }
}
```

**Problem:** If parsing fails, the error message is generic "gyro" instead of showing which field or line. Line numbers aren't tracked.

**Risk:** Difficult debugging of malformed motion logs.

---

### 8. **DNG Export Uses Unchecked Matrix Operations**
**File:** `traw_to_dng.py`, lines 86-94  
**Severity:** MEDIUM  
**Issue:** Camera matrix calculations use floating-point values without range validation.

```python
cm = matrix(row["color_transform1"])
if cm is None: raise ValueError("Missing camera color matrix")
# ...
gains = [rational(row[k]) for k in ("red_gain", "green_even_gain", "green_odd_gain", "blue_gain")]
if min(gains) <= 0: raise ValueError("Invalid white-balance gains")
green = (gains[1] + gains[2]) / 2
neutral = [green/gains[0], Fraction(1), green/gains[3]]
```

**Problem:** Neutral gains are calculated but could result in extreme values if gains are very small. No upper bound checks exist. Division by `gains[0]` or `gains[3]` only checks `> 0`, not finite representation.

**Risk:** NaN or infinity values in DNG metadata could break DNG readers.

---

### 9. **Heartbeat Timeout Not Thread-Safe for All Accesses**
**File:** `remote_capture.py`, lines 265-276  
**Severity:** MEDIUM  
**Issue:** The `Heartbeat` class uses a lock in `update()` and `status()`, but `run()` accesses shared state without consistent locking.

```python
def trip(self, reason, now):
    if self.alarm != reason:  # NO LOCK HERE
        self.alarm = reason
        self.ring_until = now + 60
        print("TurtleCam ALERT: " + reason, flush=True)

def run(self, token, stop, sound=True):
    next_beep = 0
    while not stop.is_set():
        # ...
        if sound and now >= next_beep and self.status()["ringing"]:  # Accesses via method
```

**Problem:** `trip()` modifies `self.alarm` and `self.ring_until` without acquiring the lock. These are also read in `status()` under the lock. Race condition between writer and reader.

**Risk:** Stale alarm state, missed alerts, or inconsistent watchdog behavior.

---

### 10. **CRC32 Signed/Unsigned Comparison Issue**
**File:** `remote_capture.py`, line 89  
**Severity:** LOW-MEDIUM  
**Issue:** CRC32 comparison uses `zlib.crc32()` which returns a signed integer in Python 2 but unsigned in Python 3.

```python
if zlib.crc32(data[:-4]) != struct.unpack_from("<I", data, len(data)-4)[0]:
    raise ValueError("RAW CRC")
```

**Problem:** While Python 3 handles this correctly, the comparison could fail on edge cases if the CRC value has the high bit set (> 2^31-1) due to signed/unsigned mismatch in older Python versions or different platforms.

**Risk:** False CRC failures on certain frame patterns.

---

## Minor Issues

### 11. **Hardcoded Buffer Limits**
**File:** `remote_capture.py`, line 23  
**Severity:** LOW  
**Issue:** `MAX_FRAME = 128 * 1024 * 1024` is hardcoded.

```python
MAX_FRAME = 128 * 1024 * 1024
```

**Problem:** Doesn't match the Rust side `MAX = 128 * 1024 * 1024` defined in `raw.rs:3`. Future changes could cause mismatch. No configuration or comment explaining the choice.

**Risk:** Inconsistent validation between phone and laptop.

---

### 12. **Missing Bounds Check on TIFF Tag Data**
**File:** `traw_to_dng.py`, line 124  
**Severity:** LOW  
**Issue:** When creating TIFF tags, the offset calculation doesn't validate alignment.

```python
start = 8 + 2 + len(tags) * 12 + 4
for key, (kind, values) in sorted(tags.items()):
    data, count = pack_tag(kind, values)
    if len(data) <= 4: field = data.ljust(4, b"\x00")
    else:
        field = struct.pack("<I", start + len(extras))
        extras.extend(data)
        if len(extras) % 2: extras.append(0)  # Padding
```

**Problem:** While padding is added, it's only added after each tag, not before. If a tag has odd length, the next tag's offset could be misaligned.

**Risk:** Malformed TIFF output readable by some tools but not others.

---

### 13. **Unvalidated Regex in Heartbeat**
**File:** `remote_capture.py`, line 281  
**Severity:** LOW  
**Issue:** Heartbeat packet parsing uses a regex that could be DoSed.

```python
if not re.fullmatch(r"[0-9]+ (active|saving|idle|end) [0-9]+ [0-9]+", packet):
```

**Problem:** The regex is simple and not vulnerable to ReDoS, but there's no timeout on regex matching. If `packet` is extremely long (not 65536 limited), regex could hang.

**Risk:** Very low, but watchdog thread could stall.

---

### 14. **File Handle Not Always Closed on Exception**
**File:** `studio.py`, lines 186-191  
**Severity:** LOW  
**Issue:** When running the motion subprocess, if `child.wait()` fails, resources might not be fully released.

```python
with subprocess.Popen(args, cwd=ROOT, stdin=subprocess.PIPE, stdout=result, text=True) as child:
    for row in csv.DictReader(report):
        print(row["sensor_timestamp_ns"], row["exposure_ns"], row["rolling_shutter_ns"], file=child.stdin)
    child.stdin.close()
    if child.wait(): raise RuntimeError("Incomplete motion output")
```

**Problem:** While the context manager handles cleanup, explicitly closing `stdin` before checking return code is correct, but if an exception occurs during the loop, stderr is never captured for debugging.

**Risk:** Silent subprocess failures with no error output.

---

### 15. **Incorrect Chunk Size Assumption**
**File:** `core/src/raw.rs`, lines 72-77  
**Severity:** LOW  
**Issue:** The `pack_tiles()` function assumes 80-byte chunks but doesn't validate input length.

```python
pub fn pack_tiles(data: &[u8], out: &mut Vec<u8>) {
    out.clear();
    for tile in data.chunks(80) {
        let groups = tile.len() / 5;
        let mut flags = 0u32;
        for g in tile.as_chunks::<5>().0.iter() {
```

**Problem:** `tile.len() / 5` for the last chunk might not equal `tile.as_chunks::<5>().0.len()` if the tile is not a multiple of 5 bytes. The incomplete chunk is silently dropped.

**Risk:** Data loss in tile compression for certain frame sizes.

---

## Summary Table

| # | Issue | File | Severity | Type |
|---|-------|------|----------|------|
| 1 | Integer underflow on h=0 | raw.rs | HIGH | Logic Error |
| 2 | Unsafe chunk iteration | raw.rs | HIGH | Data Corruption |
| 3 | Path traversal risk | remote_capture.py | MEDIUM | Security |
| 4 | Weak CRC validation | raw.rs | MEDIUM | Security |
| 5 | Stale timing data | lib.rs | MEDIUM | Logic Error |
| 6 | Missing stream validation | profile.rs | MEDIUM | Logic Error |
| 7 | Poor error messages | motion.rs | MEDIUM | Debugging |
| 8 | Unchecked matrix math | traw_to_dng.py | MEDIUM | Logic Error |
| 9 | Race condition | remote_capture.py | MEDIUM | Concurrency |
| 10 | CRC signed/unsigned | remote_capture.py | LOW-MEDIUM | Edge Case |
| 11 | Hardcoded buffer limit | remote_capture.py | LOW | Maintainability |
| 12 | TIFF alignment | traw_to_dng.py | LOW | Edge Case |
| 13 | Unvalidated regex | remote_capture.py | LOW | DoS Risk |
| 14 | Missing error capture | studio.py | LOW | Debugging |
| 15 | Chunk size mismatch | raw.rs | LOW | Data Loss |

## Recommendations

1. **Immediate:** Fix the height=0 underflow (issue #1) and chunk alignment issues (#2, #15)
2. **Important:** Add thread-safe locking to Heartbeat (issue #9) and validate stream parameters (issue #6)
3. **Polish:** Improve error messages (issue #7), add subprocess stderr capture (issue #14)
4. **Future:** Consider stronger checksums for security-critical operations (issue #4)
