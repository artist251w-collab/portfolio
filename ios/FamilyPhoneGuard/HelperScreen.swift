import SwiftUI
import MapKit
import CryptoKit
import Security
import FirebaseAuth
import FirebaseFirestore

private enum HelperKeys {
    static func load(_ id: String) -> Data? {
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: "FamilyHelper", kSecAttrAccount as String: id, kSecReturnData as String: true, kSecMatchLimit as String: kSecMatchLimitOne]
        var result: CFTypeRef?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess else { return nil }
        return result as? Data
    }
    static func save(_ data: Data, id: String) throws {
        let query: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: "FamilyHelper", kSecAttrAccount as String: id]
        let attributes: [String: Any] = [kSecValueData as String: data, kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly]
        let status = SecItemUpdate(query as CFDictionary, attributes as CFDictionary)
        if status == errSecItemNotFound {
            var item = query; attributes.forEach { item[$0.key] = $0.value }
            let added = SecItemAdd(item as CFDictionary, nil)
            guard added == errSecSuccess else { throw NSError(domain: NSOSStatusErrorDomain, code: Int(added)) }
        } else if status != errSecSuccess { throw NSError(domain: NSOSStatusErrorDomain, code: Int(status)) }
    }
}

final class HelperSession: ObservableObject {
    @Published var image: UIImage?
    @Published var active = false
    @Published var battery: Int?
    @Published var coordinate: CLLocationCoordinate2D?
    @Published var locationDate: Date?
    @Published var capturedAt: Date?
    @Published var error = ""
    @Published var keyText = ""
    private let familyId: String
    private let keyId: String
    private var key: Data?
    private var sessionId = ""
    private var listener: ListenerRegistration?
    private var lastCapture: Date?
    init(familyId: String) {
        self.familyId = familyId
        keyId = "\(Auth.auth().currentUser?.uid ?? ""):\(familyId)"
        key = HelperKeys.load(keyId)
        if let key = key { keyText = key.map { String(format: "%02x", $0) }.joined() }
        listener = Firestore.firestore().document("families/\(familyId)/helper/current").addSnapshotListener { [weak self] snapshot, error in
            guard let self = self else { return }
            if let error = error { self.error = error.localizedDescription; return }
            guard let data = snapshot?.data() else { self.clear(); return }
            self.handle(data)
        }
    }
    deinit { listener?.remove() }
    private func clear() { active = false; image = nil; coordinate = nil; battery = nil; capturedAt = nil; sessionId = ""; lastCapture = nil }
    func generate() {
        var bytes = [UInt8](repeating: 0, count: 32)
        guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else { error = "Could not generate a key."; return }
        keyText = bytes.map { String(format: "%02x", $0) }.joined()
        saveKey()
    }
    func saveKey() {
        let hex = keyText.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard hex.range(of: "^[0-9a-f]{64}$", options: .regularExpression) != nil else { error = "Enter a 64-character hexadecimal key."; return }
        var data = Data(); var index = hex.startIndex
        while index < hex.endIndex {
            let next = hex.index(index, offsetBy: 2)
            guard let byte = UInt8(hex[index..<next], radix: 16) else { error = "Invalid key."; return }
            data.append(byte); index = next
        }
        do { try HelperKeys.save(data, id: keyId); key = data; keyText = hex }
        catch { self.error = "Keychain error: \(error.localizedDescription)" }
    }
    private func handle(_ data: [String: Any]) {
        guard let session = data["sessionId"] as? String, let nonceText = data["nonce"] as? String, let cipherText = data["ciphertext"] as? String, let key = key else { clear(); return }
        do {
            guard let nonce = Data(base64Encoded: nonceText), let encrypted = Data(base64Encoded: cipherText), encrypted.count >= 16 else { throw NSError(domain: "FamilyHelper", code: 1) }
            let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: nonce), ciphertext: encrypted.dropLast(16), tag: encrypted.suffix(16))
            let plain = try AES.GCM.open(box, using: SymmetricKey(data: key), authenticating: Data("\(familyId)|stream|\(session)".utf8))
            guard let object = try JSONSerialization.jsonObject(with: plain) as? [String: Any] else { throw NSError(domain: "FamilyHelper", code: 2) }
            if data["active"] as? Bool != true { clear(); return }
            guard let millis = object["capturedAt"] as? Double else { throw NSError(domain: "FamilyHelper", code: 3) }
            let time = Date(timeIntervalSince1970: millis / 1000)
            if session != sessionId { lastCapture = nil }
            if let previous = lastCapture, time < previous { return }
            lastCapture = time; sessionId = session; capturedAt = time
            active = true; battery = object["battery"] as? Int
            if let encoded = object["image"] as? String, let bytes = Data(base64Encoded: encoded) { image = UIImage(data: bytes) } else { image = nil }
            if let lat = object["latitude"] as? Double, let lon = object["longitude"] as? Double {
                coordinate = CLLocationCoordinate2D(latitude: lat, longitude: lon)
                if let ms = object["locationTime"] as? Double { locationDate = Date(timeIntervalSince1970: ms / 1000) }
            } else { coordinate = nil; locationDate = nil }
        } catch { clear(); self.error = "Could not authenticate the helper stream. Check the private key." }
    }
    func send(type: String, url: String? = nil, packageName: String? = nil) {
        guard let key = key, active, let capturedAt = capturedAt, abs(capturedAt.timeIntervalSinceNow) < 30, !sessionId.isEmpty else { error = "No recent active session."; return }
        var content: [String: Any] = ["type": type]
        if let url = url { content["url"] = url }
        if let packageName = packageName { content["package"] = packageName }
        do {
            let plain = try JSONSerialization.data(withJSONObject: content)
            let ref = Firestore.firestore().collection("families/\(familyId)/helperCommands").document()
            let aad = Data("\(familyId)|command|\(sessionId)|\(ref.documentID)".utf8)
            let sealed = try AES.GCM.seal(plain, using: SymmetricKey(data: key), authenticating: aad)
            let nonce = Data(sealed.nonce)
            let cipher = sealed.ciphertext + sealed.tag
            ref.setData(["sessionId": sessionId, "nonce": nonce.base64EncodedString(), "ciphertext": cipher.base64EncodedString(), "createdAt": FieldValue.serverTimestamp()]) { [weak self] error in if let error = error { self?.error = error.localizedDescription } }
        } catch { self.error = error.localizedDescription }
    }
}

struct HelperScreen: View {
    @StateObject private var helper: HelperSession
    @State private var url = ""
    @State private var packageName = ""
    @State private var showKey = false
    @State private var confirmNewKey = false
    @State private var now = Date()
    private let timer = Timer.publish(every: 2, on: .main, in: .common).autoconnect()
    init(familyId: String) { _helper = StateObject(wrappedValue: HelperSession(familyId: familyId)) }
    private var fresh: Bool { helper.active && helper.capturedAt.map { abs(now.timeIntervalSince($0)) < 30 } == true }
    var body: some View {
        Form {
            Section("Private session key") {
                Text("This separate key encrypts screen frames, location and requests on the devices. Share it directly with the family member, not through Firebase. Store it safely; generating a new key requires re-pairing the key on their phone.").font(.footnote)
                if showKey { TextField("64-character key", text: $helper.keyText, axis: .vertical).textInputAutocapitalization(.never).autocorrectionDisabled().font(.caption.monospaced()).textSelection(.enabled) }
                Button(showKey ? "Hide key" : "Show or enter key") { showKey.toggle() }
                if showKey { Button("Save entered key") { helper.saveKey() }; Button("Generate a new private key") { confirmNewKey = true } }
            }
            Section("Shared phone") {
                LabeledContent("Status", value: fresh ? "Sharing active" : "Not sharing / no recent frame")
                if fresh, let battery = helper.battery { LabeledContent("Battery", value: "\(battery)%") }
                if fresh, let image = helper.image { Image(uiImage: image).resizable().scaledToFit().accessibilityLabel("Shared screen") }
                if fresh, let coordinate = helper.coordinate {
                    Map(coordinateRegion: .constant(MKCoordinateRegion(center: coordinate, span: MKCoordinateSpan(latitudeDelta: 0.02, longitudeDelta: 0.02))), annotationItems: [MapPinPoint(coordinate: coordinate)]) { point in MapMarker(coordinate: point.coordinate) }.frame(height: 200)
                    if let date = helper.locationDate { LabeledContent("Location fix") { Text(date, style: .relative) } }
                }
                Text("Frames are sampled approximately every three seconds, not video. Sharing starts only after approval on the other phone.").font(.footnote)
            }
            Section("Requests") {
                Button("Ring phone") { helper.send(type: "ring") }.disabled(!fresh)
                TextField("https://example.com", text: $url).textInputAutocapitalization(.never).keyboardType(.URL).autocorrectionDisabled()
                Button("Request to open link") {
                    guard let parsed = URL(string: url), ["http", "https"].contains(parsed.scheme?.lowercased() ?? ""), parsed.host != nil, url.count <= 2048 else { helper.error = "Enter a valid HTTP or HTTPS URL."; return }
                    helper.send(type: "open_url", url: url)
                }.disabled(!fresh)
                TextField("Android app package (e.g. com.google.android.youtube)", text: $packageName).textInputAutocapitalization(.never).autocorrectionDisabled()
                Button("Request to open app") {
                    guard packageName.count <= 255, packageName.range(of: "^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$", options: .regularExpression) != nil else { helper.error = "Enter a valid Android app package name."; return }
                    helper.send(type: "open_app", packageName: packageName)
                }.disabled(!fresh)
                Text("The family member must review and approve each app or link on their phone.").font(.footnote)
            }
        }
        .navigationTitle("Family Helper")
        .onReceive(timer) { now = $0 }
        .alert("Family Helper", isPresented: Binding(get: { !helper.error.isEmpty }, set: { if !$0 { helper.error = "" } })) { Button("OK") { helper.error = "" } } message: { Text(helper.error) }
        .confirmationDialog("Replace the private key? The other phone must use the same new key.", isPresented: $confirmNewKey) { Button("Generate new key", role: .destructive) { helper.generate() }; Button("Cancel", role: .cancel) {} }
    }
}
private struct MapPinPoint: Identifiable { let id = UUID(); let coordinate: CLLocationCoordinate2D }
