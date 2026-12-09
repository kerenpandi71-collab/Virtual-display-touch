use jni::objects::{JClass, JFloatArray};
use jni::sys::{jfloat, jint};
use jni::JNIEnv;

fn compute_layout_impl(
    src_w: i32,
    src_h: i32,
    dst_w: i32,
    dst_h: i32,
    mode: i32,
    scale_w: f32,
    scale_h: f32,
    offset_x: f32,
    offset_y: f32,
) -> [f32; 4] {
    if src_w <= 0 || src_h <= 0 || dst_w <= 0 || dst_h <= 0 {
        return [0.0, 0.0, 0.0, 0.0];
    }
    let (base_w, base_h) = match mode {
        0 => {
            let s = (dst_w as f32 / src_w as f32).min(dst_h as f32 / src_h as f32);
            (src_w as f32 * s, src_h as f32 * s)
        }
        1 => {
            let s = (dst_w as f32 / src_w as f32).max(dst_h as f32 / src_h as f32);
            (src_w as f32 * s, src_h as f32 * s)
        }
        2 => (dst_w as f32, dst_h as f32),
        _ => (src_w as f32, src_h as f32),
    };
    let out_w = (base_w * scale_w).max(1.0);
    let out_h = (base_h * scale_h).max(1.0);
    let x = (dst_w as f32 - out_w) / 2.0 + offset_x * dst_w as f32 / 2.0;
    let y = (dst_h as f32 - out_h) / 2.0 + offset_y * dst_h as f32 / 2.0;
    [out_w, out_h, x, y]
}

#[no_mangle]
pub extern "system" fn Java_com_vdt_virtualdisplay_NativeBridge_nativeComputeLayout(
    mut env: JNIEnv,
    _class: JClass,
    src_w: jint,
    src_h: jint,
    dst_w: jint,
    dst_h: jint,
    mode: jint,
    scale_w: jfloat,
    scale_h: jfloat,
    offset_x: jfloat,
    offset_y: jfloat,
    out: JFloatArray,
) {
    let result = compute_layout_impl(
        src_w, src_h, dst_w, dst_h, mode, scale_w, scale_h, offset_x, offset_y,
    );
    let _ = env.set_float_array_region(&out, 0, &result);
}
