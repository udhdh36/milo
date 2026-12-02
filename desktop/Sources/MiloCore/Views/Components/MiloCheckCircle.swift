import SwiftUI

/// Selection mark used in pickers / multi-select lists: an empty ring when off,
/// an accent-filled circle with the Android CHECK icon when on.
public struct MiloCheckCircle: View {
    @Environment(\.miloPalette) private var palette
    public let checked: Bool
    public var size: CGFloat = 18

    public init(checked: Bool, size: CGFloat = 18) {
        self.checked = checked
        self.size = size
    }

    public var body: some View {
        ZStack {
            if checked {
                Circle().fill(palette.accent)
                MiloIconView(.CHECK, size: size * 0.64, lineWidth: max(1.6, size * 0.11))
                    .foregroundStyle(palette.onAccent)
            } else {
                Circle().stroke(palette.borderStrong, lineWidth: 1.5)
            }
        }
        .frame(width: size, height: size)
    }
}
