import Foundation
import Network
import Security

/// The test bundle receives a fresh, untrusted identity at build time. Neither client
/// receives a custom anchor. Accepting the connection would deliver an ordinary 200 page.
enum LoopbackTLS {
    final class ConnectionCount: @unchecked Sendable {
        private let lock = NSLock()
        private var count = 0
        private var requests = 0

        var value: Int { lock.withLock { count } }
        var requestCount: Int { lock.withLock { requests } }
        func record() { lock.withLock { count += 1 } }
        func recordRequest() { lock.withLock { requests += 1 } }
    }

    // Before .ready a listener bound to .any may report a non-nil port of zero.
    static func readyPort(_ server: NWListener) -> NWEndpoint.Port? {
        guard case .ready = server.state, let port = server.port, port != .any else { return nil }
        return port
    }

    static func start(identityURL: URL, connections: ConnectionCount) async throws -> NWListener {
        let data = try Data(contentsOf: identityURL)
        let options = [kSecImportExportPassphrase as String: "localhost"]
        var imported: CFArray?
        let status = SecPKCS12Import(data as CFData, options as CFDictionary, &imported)
        guard status == errSecSuccess,
              let items = imported as? [[String: Any]],
              let raw = items.first?[kSecImportItemIdentity as String],
              let identity = sec_identity_create(raw as! SecIdentity) else {
            throw NSError(domain: NSOSStatusErrorDomain, code: Int(status))
        }

        let tls = NWProtocolTLS.Options()
        sec_protocol_options_set_local_identity(tls.securityProtocolOptions, identity)
        let params = NWParameters(tls: tls, tcp: NWProtocolTCP.Options())
        params.requiredLocalEndpoint = .hostPort(host: "127.0.0.1", port: .any)
        let server = try NWListener(using: params)
        let queue = DispatchQueue(label: "kira.tests.loopback.tls")
        server.newConnectionHandler = { connection in
            connections.record()
            connection.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    connection.receive(minimumIncompleteLength: 1, maximumLength: 4096) { data, _, _, _ in
                        guard let data, !data.isEmpty else { return connection.cancel() }
                        connections.recordRequest()
                        let response = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\nConnection: close\r\n\r\n[]"
                        connection.send(content: Data(response.utf8), completion: .contentProcessed { _ in
                            connection.cancel()
                        })
                    }
                case .failed, .cancelled:
                    connection.stateUpdateHandler = nil
                    connection.cancel()
                default:
                    break
                }
            }
            connection.start(queue: queue)
        }
        server.start(queue: queue)
        return server
    }
}
