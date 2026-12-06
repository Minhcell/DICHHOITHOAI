# Dịch Hội Thoại AI

App dịch hội thoại giữa 2 người (A nói tiếng nước ngoài, B nói tiếng Việt), chạy **offline và online** trên **PC (Windows)** và **Android**.

- Tự nhận biết ngôn ngữ (hoặc chọn trước ngôn ngữ người A) – 43 ngôn ngữ thông dụng, gồm đủ các biến thể tiếng Trung (Phổ thông giản thể/phồn thể, Quảng Đông, Tứ Xuyên, Đông Bắc, Mân Nam, Triều Châu, Hakka, Thượng Hải).
- Ngắt câu thông minh bằng Silero VAD: chỉ dịch khi người nói **dứt câu** (im lặng ≥ 0,8 giây, chỉnh được) → không dịch thiếu từ.
- Hiển thị từng câu: người nói, ngôn ngữ, giờ, câu gốc + bản dịch tiếng Việt (câu tiếng Việt của B được dịch sang ngôn ngữ của A).
- Tóm tắt nội dung hai người (offline: trích ý chính; online: Gemini nếu nhập khóa miễn phí).
- PC: Whisper small + NLLB-200 (offline), Google Translate (online). Xuất Word/TXT.
- Android: Whisper (sherpa-onnx) + ML Kit (offline), Google Translate (online).

Build tự động bằng GitHub Actions khi đẩy tag `v*`.

COPYRIGHT BY @ THANH MINH - ĐỘI 1 - PA06
