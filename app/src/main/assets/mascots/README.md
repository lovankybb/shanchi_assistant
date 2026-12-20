# 3D Mascot `.glb` Assets (`LIVELY` Mode)

Đặt các file `.glb` (glTF 2.0 binary) tương ứng với 4 linh vật từ `figma/` vào thư mục này:

- `corgi.glb` — tương ứng `figma/corgi.png` (`BubbleStyle.CORGI`)
- `penguin.glb` — tương ứng `figma/penguin.png` (`BubbleStyle.PENGUIN`)
- `rabbit.glb` — tương ứng `figma/rabbit.png` (`BubbleStyle.RABBIT`)
- `iguana.glb` — tương ứng `figma/iguana.png` (`BubbleStyle.IGUANA`)

Nếu thiếu file `.glb` của linh vật nào, ứng dụng sẽ tự động fallback về bộ render OpenGL ES 2.0 thủ tục cho linh vật đó mà không bị lỗi.

## Quy chuẩn xuất `.glb` (Blender / Meshy / Tripo3D)

1. **Hệ tọa độ & kích thước**:
   - `+Y` hướng lên, mặt linh vật quay về `+Z`.
   - Đáy chân chạm `y = 0`, tâm X/Z gần `(0, 0)`. (Nếu khác tỷ lệ, `GlbRigAnimator` sẽ tự động chuẩn hóa theo bounding box).
2. **Đa giác & Texture**:
   - Khuyến nghị `2.000 – 12.000` triangles/model để đạt 60fps trên overlay `59dp–88dp`.
   - Nhúng sẵn texture BaseColor (`512×512` hoặc `1024×1024`) bên trong `.glb`.
   - `metallic = 0`, `roughness = 0.78–0.92` cho chất bông/nỉ (`corgi`, `rabbit`, `iguana`) và `0.35–0.55` cho chất vinyl mịn (`penguin`).
3. **Tên node/bone được nhận diện tự động** *(tùy chọn — không có vẫn chạy chuyển động toàn thân)*:
   - `root`, `body`, `head`
   - `ear_l` / `ear.L`, `ear_r` / `ear.R` (hoặc `frill_l`, `frill_r`)
   - `arm_l` / `arm.L` (hoặc `flipper_l`), `arm_r` / `arm.R` (hoặc `flipper_r`)
   - `leg_fl`, `leg_fr`, `leg_bl`, `leg_br` (hoặc `leg_l`, `leg_r`, `foot_l`, `foot_r`)
   - `tail`, `eye_l`, `eye_r`, `jaw` / `mouth`
4. **Tên animation clip được nhận diện tự động** *(tùy chọn)*:
   - `idle`, `walk`, `trot`, `sit`, `nap`, `wave`, `happy`, `speak`

## Kiểm tra trước khi build APK

```bash
python3 scripts/validate_glb.py app/src/main/assets/mascots
```
