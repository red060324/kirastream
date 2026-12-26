import Foundation
import Network
import Security

/// The test bundle receives a fresh, untrusted identity at build time. Neither client
/// receives a custom anchor. Accepting the connection would deliver an ordinary 200 page.
enum LoopbackTLS {
    static func start(identityURL: URL) throws -> NWListener {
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
            connection.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    let response = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
                    connection.send(content: Data(response.utf8), completion: .contentProcessed { _ in
                        connection.cancel()
                    })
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
