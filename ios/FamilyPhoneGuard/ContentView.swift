import SwiftUI
import FirebaseFirestore
import FirebaseStorage

struct ContentView: View {
    @EnvironmentObject private var model: GuardModel
    @State private var email = ""
    @State private var password = ""
    @State private var existingFamily = ""
    @State private var latitude = ""
    @State private var longitude = ""
    @State private var radius = "200"
    @State private var now = Date()
    @State private var confirmNewFamily = false
    private let timer = Timer.publish(every: 30, on: .main, in: .common).autoconnect()
    private var lastActive: Date? { (model.status["lastActive"] as? Timestamp)?.dateValue() }
    private var isOnline: Bool { guard let date = lastActive else { return false }; return now.timeIntervalSince(date) < 30 * 60 }
    var body: some View {
        NavigationStack {
            Form {
                if model.user == nil {
                    Section("Owner sign in") {
                        TextField("Email", text: $email).textInputAutocapitalization(.never).keyboardType(.emailAddress).autocorrectionDisabled()
                        SecureField("Password", text: $password)
                        Button("Sign in") { model.signIn(email: email, password: password, create: false) }
                        Button("Create owner account") { model.signIn(email: email, password: password, create: true) }
                    }
                } else if model.familyId.isEmpty {
                    Section("Connect your family") {
                        Button("Create family and pairing code") { model.createFamily() }
                        Text("Or restore a family on this account using its family ID.")
                        TextField("Family ID", text: $existingFamily).textInputAutocapitalization(.never).autocorrectionDisabled()
                        Button("Restore family") { model.attach(id: existingFamily) }
                    }
                    Button("Sign out") { model.signOut() }
                } else {
                    Section("Family Helper") {
                        NavigationLink("Open consent-based screen sharing") { HelperScreen(familyId: model.familyId) }
                    }
                    Section("Elder phone") {
                        LabeledContent("Connection", value: lastActive == nil ? "No check-in yet" : (isOnline ? "Recently online" : "May be offline"))
                        LabeledContent("Battery", value: (model.status["battery"] as? Int).map { "\($0)%" } ?? "Unknown")
                        if let date = lastActive { LabeledContent("Last check-in") { Text(date, style: .relative) } }
                        Text("Connection status is an estimate, not proof that the phone is on or off.").font(.footnote).foregroundStyle(.secondary)
                        HStack { Button("Lock") { model.command("lock") }; Spacer(); Button("Unlock") { model.command("unlock") }; Spacer(); Button("Ring") { model.command("ring") } }
                        Text("Commands are queued and delivery may be delayed. Unlock affects the child lock, not Device Owner kiosk protection.").font(.footnote).foregroundStyle(.secondary)
                    }
                    if !model.pairingCode.isEmpty {
                        Section("One-time pairing code") {
                            Text(model.pairingCode).font(.system(.caption, design: .monospaced)).textSelection(.enabled)
                            Text("Enter this entire code on the elder phone within 15 minutes. It disappears when you sign out; keep the family ID to restore access.").font(.footnote)
                        }
                    }
                    if model.pairingCode.isEmpty { Button("Generate a pairing code for an unpaired phone") { model.issuePairingCode() } }
                    Section("Home mode") {
                        LabeledContent("Mode", value: model.mode == "home" ? "Home" : "Away")
                        Text("At home, individual wrong-PIN alerts are muted; photo, SOS and blocked-attempt alerts remain on. Away mode includes all alerts. Region events can be delayed.").font(.footnote).foregroundStyle(.secondary)
                        TextField("Home latitude", text: $latitude).keyboardType(.numbersAndPunctuation)
                        TextField("Home longitude", text: $longitude).keyboardType(.numbersAndPunctuation)
                        TextField("Radius in metres (100–1000)", text: $radius).keyboardType(.numberPad)
                        Button("Set home region") {
                            guard let lat = Double(latitude), let lon = Double(longitude), let r = Double(radius) else { model.error = "Enter valid home coordinates and radius."; return }
                            model.configureHome(latitude: lat, longitude: lon, radius: r)
                        }
                        Text(model.homeConfigured ? "Home region configured; allow Always location access for background updates." : "Enter home coordinates to enable region monitoring.").font(.footnote)
                    }
                    Section("Activity and security photos") {
                        if model.events.isEmpty { Text("No activity yet.") }
                        ForEach(model.events) { event in
                            VStack(alignment: .leading, spacing: 6) {
                                Text(event.message).font(.headline)
                                Text(event.type.replacingOccurrences(of: "_", with: " ").capitalized).font(.caption).foregroundStyle(.secondary)
                                if let date = event.date { Text(date, style: .date) + Text(" ") + Text(date, style: .time) }
                                if let lat = event.latitude, let lon = event.longitude, let url = URL(string: "https://maps.apple.com/?ll=\(lat),\(lon)") { Link("View SOS location", destination: url) }
                                if let path = event.photoPath { PhotoView(path: path) }
                            }.padding(.vertical, 4)
                        }
                    }
                    Section {
                        Text("Family ID: \(model.familyId)").font(.caption).textSelection(.enabled)
                        TextField("Switch to an existing family ID", text: $existingFamily).textInputAutocapitalization(.never).autocorrectionDisabled()
                        Button("Switch family") { model.attach(id: existingFamily) }
                        Button("Create another family") { confirmNewFamily = true }
                        Button("Sign out") { model.signOut() }
                    }
                }
            }
            .navigationTitle("Family Phone Guard")
            .onReceive(timer) { now = $0 }
            .confirmationDialog("Create a new family? Save your current family ID to switch back later.", isPresented: $confirmNewFamily) {
                Button("Create family") { model.createFamily() }
                Button("Cancel", role: .cancel) {}
            }
            .alert("Family Phone Guard", isPresented: Binding(get: { !model.error.isEmpty }, set: { if !$0 { model.error = "" } })) { Button("OK") { model.error = "" } } message: { Text(model.error) }
        }
    }
}

struct PhotoView: View {
    let path: String
    @State private var image: UIImage?
    @State private var failed = false
    var body: some View {
        Group {
            if let image = image { Image(uiImage: image).resizable().scaledToFit().frame(maxHeight: 240).accessibilityLabel("Security photo") }
            else if failed { Text("Photo unavailable").font(.caption) }
            else { ProgressView("Loading photo") }
        }.task(id: path) {
            do { let data = try await Storage.storage().reference(withPath: path).data(maxSize: 5 * 1024 * 1024); image = UIImage(data: data); if image == nil { failed = true } }
            catch { failed = true }
        }
    }
}
