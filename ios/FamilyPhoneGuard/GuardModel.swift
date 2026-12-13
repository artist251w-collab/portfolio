import Foundation
import Combine
import FirebaseAuth
import FirebaseFirestore
import FirebaseFunctions
import FirebaseMessaging
import FirebaseStorage
import CoreLocation

struct GuardEvent: Identifiable {
    let id: String
    let type: String
    let message: String
    let date: Date?
    let photoPath: String?
    let latitude: Double?
    let longitude: Double?
}

final class GuardModel: NSObject, ObservableObject, CLLocationManagerDelegate {
    @Published var user: User?
    @Published var familyId = ""
    @Published var pairingCode = ""
    @Published var error = ""
    @Published var status: [String: Any] = [:]
    @Published var events: [GuardEvent] = []
    @Published var mode = "away"
    @Published var homeConfigured = false
    private let location = CLLocationManager()
    private var listeners: [ListenerRegistration] = []
    private var authHandle: AuthStateDidChangeListenerHandle?
    private let defaults = UserDefaults.standard
    private let regionName = "family-phone-guard-home"
    private var observer: NSObjectProtocol?
    private var functions: Functions { Functions.functions() }

    override init() {
        super.init()
        location.delegate = self
        homeConfigured = location.monitoredRegions.contains { $0.identifier == regionName }
        mode = defaults.string(forKey: "homeMode") ?? "away"
        authHandle = Auth.auth().addStateDidChangeListener { [weak self] _, user in
            DispatchQueue.main.async {
                guard let self = self else { return }
                self.user = user
                self.listeners.forEach { $0.remove() }; self.listeners = []
                self.status = [:]; self.events = []; self.pairingCode = ""
                self.familyId = user.flatMap { self.defaults.string(forKey: "family-\($0.uid)") } ?? ""
                if !self.familyId.isEmpty { self.listen(); self.registerToken(); self.syncMode() }
            }
        }
        observer = NotificationCenter.default.addObserver(forName: .tokenChanged, object: nil, queue: .main) { [weak self] _ in self?.registerToken() }
    }
    deinit { listeners.forEach { $0.remove() }; if let h = authHandle { Auth.auth().removeStateDidChangeListener(h) }; if let o = observer { NotificationCenter.default.removeObserver(o) } }
    func signIn(email: String, password: String, create: Bool) {
        let completion: AuthDataResultCallback = { [weak self] _, error in if let error = error { self?.error = error.localizedDescription } }
        if create { Auth.auth().createUser(withEmail: email, password: password, completion: completion) }
        else { Auth.auth().signIn(withEmail: email, password: password, completion: completion) }
    }
    func signOut() { do { try Auth.auth().signOut() } catch { self.error = error.localizedDescription } }
    func createFamily() {
        functions.httpsCallable("createFamily").call([:]) { [weak self] result, error in
            guard let self = self else { return }
            if let error = error { self.error = error.localizedDescription; return }
            guard let data = result?.data as? [String: Any], let id = data["familyId"] as? String, let code = data["code"] as? String else { self.error = "Unexpected server response"; return }
            self.attach(id: id); self.pairingCode = "\(id):\(code)"
        }
    }
    func issuePairingCode() {
        functions.httpsCallable("issuePairingCode").call(["familyId": familyId]) { [weak self] result, error in
            guard let self = self else { return }
            if let error = error { self.error = error.localizedDescription; return }
            guard let data = result?.data as? [String: Any], let code = data["code"] as? String else { self.error = "Unexpected server response"; return }
            self.pairingCode = "\(self.familyId):\(code)"
        }
    }
    func attach(id: String) {
        let id = id.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard id.range(of: "^[a-f0-9]{32}$", options: .regularExpression) != nil, let user = user else { error = "Enter a valid family ID."; return }
        listeners.forEach { $0.remove() }; listeners = []; pairingCode = ""; status = [:]; events = []; familyId = id; defaults.set(id, forKey: "family-\(user.uid)"); listen(); registerToken(); syncMode()
    }
    func listen() {
        guard !familyId.isEmpty else { return }
        let ref = Firestore.firestore().collection("families").document(familyId)
        listeners.append(ref.collection("status").document("current").addSnapshotListener { [weak self] snap, error in
            if let error = error { self?.error = error.localizedDescription; return }; self?.status = snap?.data() ?? [:]
        })
        listeners.append(ref.collection("events").order(by: "createdAt", descending: true).limit(to: 100).addSnapshotListener { [weak self] snap, error in
            if let error = error { self?.error = error.localizedDescription; return }
            self?.events = snap?.documents.map { doc in
                let d = doc.data()
                return GuardEvent(id: doc.documentID, type: d["type"] as? String ?? "event", message: d["message"] as? String ?? "", date: (d["createdAt"] as? Timestamp)?.dateValue(), photoPath: d["photoPath"] as? String, latitude: d["latitude"] as? Double, longitude: d["longitude"] as? Double)
            } ?? []
        })
    }
    func command(_ type: String) {
        functions.httpsCallable("sendCommand").call(["familyId": familyId, "type": type]) { [weak self] _, error in if let error = error { self?.error = error.localizedDescription } }
    }
    func registerToken() {
        guard user != nil, !familyId.isEmpty else { return }
        Messaging.messaging().token { [weak self] token, error in
            guard let self = self, let token = token, error == nil else { return }
            self.functions.httpsCallable("registerOwner").call(["familyId": self.familyId, "token": token]) { _, error in if let error = error { self.error = error.localizedDescription } }
        }
    }
    func configureHome(latitude: Double, longitude: Double, radius: Double) {
        guard CLLocationManager.isMonitoringAvailable(for: CLCircularRegion.self), (-90...90).contains(latitude), (-180...180).contains(longitude), (100...1000).contains(radius) else { error = "Use valid coordinates and a radius from 100 to 1000 metres."; return }
        location.monitoredRegions.filter { $0.identifier == regionName }.forEach { location.stopMonitoring(for: $0) }
        let region = CLCircularRegion(center: CLLocationCoordinate2D(latitude: latitude, longitude: longitude), radius: min(radius, location.maximumRegionMonitoringDistance), identifier: regionName)
        region.notifyOnEntry = true; region.notifyOnExit = true
        location.startMonitoring(for: region); location.requestState(for: region); homeConfigured = true
        if location.authorizationStatus == .notDetermined { location.requestWhenInUseAuthorization() }
        else if location.authorizationStatus == .authorizedWhenInUse { location.requestAlwaysAuthorization() }
    }
    func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        if manager.authorizationStatus == .authorizedWhenInUse && homeConfigured { manager.requestAlwaysAuthorization() }
    }
    func locationManager(_ manager: CLLocationManager, didStartMonitoringFor region: CLRegion) { manager.requestState(for: region) }
    func locationManager(_ manager: CLLocationManager, didEnterRegion region: CLRegion) { if region.identifier == regionName { setMode("home") } }
    func locationManager(_ manager: CLLocationManager, didExitRegion region: CLRegion) { if region.identifier == regionName { setMode("away") } }
    func locationManager(_ manager: CLLocationManager, didDetermineState state: CLRegionState, for region: CLRegion) {
        guard region.identifier == regionName else { return }
        if state == .inside { setMode("home") } else if state == .outside { setMode("away") }
    }
    func locationManager(_ manager: CLLocationManager, monitoringDidFailFor region: CLRegion?, withError error: Error) { self.error = error.localizedDescription }
    private func setMode(_ value: String) { mode = value; defaults.set(value, forKey: "homeMode"); syncMode() }
    private func syncMode() {
        guard user != nil, !familyId.isEmpty else { return }
        functions.httpsCallable("updateMode").call(["familyId": familyId, "mode": mode]) { [weak self] _, error in if let error = error { self?.error = error.localizedDescription } }
    }
}
