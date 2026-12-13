# LeafSkins trên Leaf 26.3 · Đối chiếu GUI và kiểm tra phòng thủ

## Tài liệu và phạm vi

Không tìm thấy `degins.md`. Đã đọc hai tài liệu trước khi sửa mã.

- `DESIGN.md` ở thư mục gốc là hệ thống thiết kế của Teams. Áp dụng mục 2–6 và 8 cho chữ small caps, dấu tiếng Việt, tên nguồn, màu, tiêu đề, danh sách, nút và gợi ý. Hướng dẫn về nút chat, lệnh Teams và thanh kinh nghiệm không có màn hình tương ứng trong LeafSkins.
- [docs/design.md](design.md) mô tả vòng đời phiên, xử lý trên luồng chính, kiểm tra nguồn và lưu lựa chọn. [README](../README.md) cùng mã nguồn gốc xác định chức năng của danh mục.

Cả hai tài liệu đều không quy định sơ đồ slot hay màn hình xác nhận của LeafSkins. Bảng sau phân biệt bố cục có sẵn với quyết định bổ sung. Slot tính từ 0 trong inventory trên.

| Màn hình | Bản gốc | Bản mới và hành vi |
| --- | --- | --- |
| Danh mục `/skin gui` | 54 ô, 0–44 là nguồn mặc định rồi tên đã lưu, bấm chọn trực tiếp | Giữ thứ tự và số ô. Tiêu đề hiển thị trang hiện tại/tổng số trang. Bấm trái vào nguồn để xem lựa chọn, chưa áp dụng hay lưu. |
| Điều hướng | 45 lùi, 53 tiến khi có trang tương ứng | Giữ 45 và 53, thêm 49 để đóng. Mỗi lần đổi trang tạo inventory và bảng hành động mới. |
| Danh mục trống | Không có lựa chọn | 22 hiển thị thông báo, 49 đóng. Ô 22 không có hành động khi trống. |
| Xác nhận | Chưa có | Thêm 27 ô. Nút xanh 11 chấp nhận, ô 13 ghi nguồn và cảnh báo, nút đỏ 15 từ chối và quay lại đúng trang. Đóng thủ công trước khi xử lý sẽ hủy lượt chọn. |

Nút dùng dấu ngoặc vuông, ✔ xanh `#99ff94` và ✖ cam đỏ `#ff7817`. Hai nút nằm trên cùng hàng, có gợi ý ℹ trong lore. Không nhúng lệnh chat vào item. Cả hai ngôn ngữ dùng MiniMessage với giá trị literal. File cũ giữ nguyên `title` và các tùy biến, khóa `gui-*` bị thiếu dùng mẫu đóng gói theo ngôn ngữ. Tên hiển thị mặc định giữ cách viết trong cấu hình. Khóa tra cứu vẫn được chuẩn hóa như cũ.

Không có ô nộp hoặc nhận đồ, giá, số lượng giao dịch, ví hay API kinh tế. Cả hai màn hình chỉ điều hướng. Không có nghiệp vụ thay đổi tiền để kiểm thử. Không thêm quyền, lệnh, bảng hay chuyển đổi dữ liệu.

## Đường gọi và phát hiện

Mốc gốc là commit `948b4c07f97319cd2982abe79d4b90cef05bec77` của LeafSkins 1.0.0. Tất cả tên file Java bên dưới thuộc `src/main/java/dev/leafskins/`. Cột đầu chỉ dòng **ở commit gốc**. Cột cuối chỉ dòng trong bản sửa.

Luồng gốc đi từ `CommandService.java:99–125,147–150` đến `SkinMenu.java:23–48,56–58` để tạo và ghi icon vào inventory trên. `SkinMenu.java:61–102` đọc holder, raw slot, kiểm tra lại holder sau khi hẹn giờ rồi đóng menu, chuyển trang hoặc gọi `SkinApplicationService.request`. Dịch vụ phân giải nguồn tại `SkinApplicationService.java:96–144`, gọi adapter và xếp việc lưu tại dòng 157–218. `ClientRefreshService.java:18–26` đọc loại cửa sổ và con trỏ. `LeafSkinAdapter.java:40–64` cập nhật hồ sơ. `JdbcRepository.java:346–370` ghi lựa chọn.

Bản gốc đã dùng bảng slot phía server, hủy click và drag từ cả hai vùng, kiểm tra một số quyền và có token phiên đăng nhập. Không thấy đường cấp đồ, lấy giá từ lore hay bằng chứng nhân đôi vật phẩm. Các phát hiện dưới đây dựa trên đọc mã và test phòng thủ, chưa đo tác động bằng client thật.

| Vị trí gốc | Điều kiện thiếu và tác động | Lớp bảo vệ mới |
| --- | --- | --- |
| `SkinMenu.java:15–28,56–58,69–84` | Holder không lưu chủ phiên. Kiểm tra lại holder không phân biệt inventory khác dùng cùng holder hoặc việc mở lại phiên đã đóng. Nếu cửa sổ bị dùng lại, thao tác có thể chạy nhầm phiên. | `SkinMenu.java:41–56,129–158,176–189,236–286` ràng buộc Player, UUID, token, inventory theo định danh đối tượng, cấu hình và danh mục. Close chỉ gỡ đúng cửa sổ. Quit, reload và disable dọn trạng thái. |
| `SkinMenu.java:67–77,90–97` | Hủy việc di chuyển nhưng vẫn chạy nghiệp vụ theo raw slot với click đặc biệt hoặc sự kiện đã bị hủy. Có thể đổi skin ngoài ý muốn. | `SkinMenu.java:160–196,252–262` hủy trước khi phân luồng, chỉ xử lý LEFT và PICKUP_ALL, con trỏ trống, sự kiện chưa bị từ chối, slot có hành động. Chặn cả drag, creative, đổi tay và thả đồ. |
| `SkinMenu.java:77–84,102`, `LeafSkins.java:223–238` | Đặt cờ clicked trước khi biết scheduler có nhận việc. Khi bị từ chối, cửa sổ mất khả năng phản hồi. Còn đóng cửa sổ trước khi kiểm tra lại quyền. | `SkinMenu.java:189–205,231–233`, `LeafSkins.java:232–258` giải phóng nút khi quá tải và giữ chỗ callback đến lúc xử lý. Kiểm tra trước chuyển màn hình. |
| `SkinMenu.java:78–97`, `SkinApplicationService.java:63–68,96–98,165–188` | Callback click chưa gắn với revision tại thời điểm chọn. Lệnh mới hơn có thể bị yêu cầu cũ ghi đè. Sau khi đóng tự động, mở cửa sổ khác không hủy kết quả GUI đang tải. | `SkinMenu.java:198–241,264–275`, `SkinApplicationService.java:130–136,197–205,266–289` tiêu thụ cửa sổ trước khi đóng, kiểm tra lại sau các sự kiện đóng. Lệnh mới thay phiên, mở cửa sổ mới vô hiệu hóa việc áp dụng GUI còn chờ. Mỗi lần hoàn tất chỉ được nhận một lần, chỉ hẹn lại khi cần trì hoãn. |
| `CommandService.java:108,173–179`, `SkinMenu.java:84–97`, `SkinApplicationService.java:165–206` | Quyền GUI, quyền của lệnh, kết nối của quản trị viên và khả năng thấy người chơi đích chỉ được kiểm tra ở đầu luồng. Thu hồi quyền trong khi phân giải hoặc chờ có thể vẫn cho áp dụng và lưu. | `SkinApplicationService.java:30–67,138–180,266–305` kiểm tra đúng người, đích, nguồn, quyền của từng lệnh và chính sách khi nhận, khi thử lại, trước áp dụng và trước xếp việc ghi. Giữ quyền riêng của random và lệnh quản trị. |
| `SkinService.java:65–78`, `SkinApplicationService.java:172–179` | Khi reset, nguồn dự phòng bị gộp vào lựa chọn có source rỗng. Việc kiểm tra lại chính sách bị bỏ qua nếu quyền protected thay đổi. | `SkinService.java:11–17,70–86`, `SkinApplicationService.java:148–164` tách nguồn dùng kiểm tra chính sách khỏi khóa sẽ lưu, giữ ngoại lệ hồ sơ gốc đã xác thực. |
| `SkinMenu.java:29–34,84–97`, `LeafSkins.java:87–97,260–281` | Phiên chỉ theo dõi cấu hình. Thay thế cùng tên hoặc thay danh mục trong lúc chọn có thể dùng kết quả cũ. Reload và sửa có thể công bố danh sách sai thứ tự. | `LeafSkins.java:78–106,290–331`, `SkinMenu.java:151–157,216–226`, `SkinApplicationService.java:138–164` kiểm tra phiên bản danh mục và nguồn đang sửa, đóng cửa sổ khi công bố danh mục, tránh chồng reload với sửa. |
| `LeafSkins.java:260–275,298–309` | Tác vụ tạo tên dùng quyền protected đã chụp, thiếu kiểm tra lại quyền quản trị trước ghi sau khi tải. | `LeafSkins.java:284–324` kiểm tra lại người gửi, quyền, nguồn và texture trước khi giao việc ghi cho luồng lưu trữ. |
| `LeafSkins.java:274–287`, `JdbcRepository.java:285–324` | Ghi tên và đọc lại danh sách là hai giao dịch. Lần đọc hỏng sau commit khiến lệnh báo lỗi trong khi dữ liệu đã đổi. | `JdbcRepository.java:285–321` đọc danh sách trong giao dịch sửa. Lỗi đọc khiến SQL rollback. Chỉ công bố snapshot đã commit. |

## Giới hạn khi lưu và hủy

- Scheduler đồng bộ của Leaf xử lý sự kiện và thao tác với người chơi. Click hẹn sang tick sau. Worker xử lý cấu hình, mạng và SQL. Hàng đợi ghi chạy tuần tự. Chỉ kiểm tra quyền Bukkit trên luồng chính.
- Sau khi đóng tự động để áp dụng, kết quả phải còn đúng phiên đăng nhập, revision và quyền. Trước khi xếp ghi, lỗi phân giải, mất phiên hoặc lỗi adapter đều chặn ghi. Cooldown chỉ giới hạn tần suất.
- Khi hồ sơ đã đổi và việc lưu đã được chấp nhận, đóng cửa sổ hay thoát game không đảo ngược giao dịch đó. Callback muộn không mở lại menu. Lỗi lưu giữ skin ở phiên hiện tại và báo `unsaved` nếu phiên còn hợp lệ. Không tự ghi lại. Gói cập nhật hồ sơ đã gửi bởi Leaf không thể rollback bằng SQL.
- Cơ chế theo dõi danh mục chỉ bao quát thay đổi trong cùng instance. Không có khóa phân tán, đồng bộ tức thời giữa các máy chủ hay bảo đảm phục hồi hàng đợi khi JVM dừng đột ngột. Tra cứu hợp lệ đã bắt đầu có thể cập nhật cache dùng chung dù lượt chọn bị hủy sau đó.

## Bằng chứng kiểm tra

Đã chạy `./scripts/prepare.sh` và `./gradlew --offline clean build` với Java 25 và Gradle 9.2.1. Bản gốc đạt 28/28. Bản sửa đạt 54/54, không bỏ qua test nào.

| Nhóm | Đạt | Phạm vi |
| --- | ---: | --- |
| [MenuTest](../src/test/java/dev/leafskins/MenuTest.java) | 25/25 | Sự kiện Leaf API, thao tác bị chặn, nguồn và quyền, trang đầu/cuối/trống, xác nhận, quay lại, đóng, full inventory, click lặp, lỗi giữa chừng, quyền bị thu hồi, đổi menu, thoát và vào lại, chỉnh danh mục, file tin nhắn cũ, SQLite. |
| [StorageTest](../src/test/java/dev/leafskins/StorageTest.java) | 6/6 | SQLite tạm, schema, chữ ký, giới hạn cache, thứ tự, rollback khi lưu hoặc đọc lại danh mục. |
| [PipelineTest](../src/test/java/dev/leafskins/PipelineTest.java) | 12/12 | Cache, giới hạn tác vụ, token, khôi phục, retry và quyết định trì hoãn. |
| [SecurityTest](../src/test/java/dev/leafskins/SecurityTest.java) | 11/11 | Chính sách nguồn, chữ ký, URL, DNS, PNG, MiniMessage và cấu hình. |

`sqliteDenialAndDuplicateConfirmation` đi qua handler, dịch vụ và SQLite thật trong thư mục tạm. Từ chối không tạo lựa chọn. Hai click chấp nhận cùng lượt chỉ tạo một dòng với revision 1. Các test handler dùng Player, Inventory, scheduler và trạng thái container mô phỏng. Đã kiểm tra hủy sự kiện và không gọi API sửa túi đồ. Chưa kiểm chứng đồng bộ client hoặc hình ảnh trong game.

Đã xác minh checksum API và kiểm tra bytecode tĩnh của Leaf 26.3 build 39. `CraftContainer$1.getTopInventory` trả đúng đối tượng inventory truyền vào cửa sổ tùy chỉnh. Đã kiểm tra tài nguyên song ngữ, metadata và lớp GUI trong JAR. Không đóng gói Mockito, JUnit hoặc Bukkit. Java 25 có cảnh báo về native access của SQLite và nạp agent Mockito trong môi trường test.

## Cần kiểm tra trên Leaf 26.3 thật

Theo [kế hoạch smoke test](smoke-test.md), kiểm tra hiển thị font, màu, độ dài title, lore và slot ở cả hai ngôn ngữ. Kiểm tra trang cuối, danh mục trống, từ chối và chấp nhận, đóng bằng Escape, chuyển nhanh sang menu khác, quit, reload, disable, mất quyền và sự kiện plugin khác can thiệp. Đối chiếu con trỏ, tay phụ, hotbar và toàn bộ túi trước và sau, kể cả túi đầy, survival và creative. Kiểm tra skin thực tế, tab, người xem, vanish, trì hoãn khi cưỡi, lưu và đăng nhập lại, và lỗi cơ sở dữ liệu. Chưa chạy server, bot, dịch vụ cấp skin bên ngoài hoặc MariaDB dùng chung.
