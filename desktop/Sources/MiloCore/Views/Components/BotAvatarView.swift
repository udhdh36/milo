import AppKit
import CoreGraphics
import SwiftUI

// MARK: - Cached 50-Animal Borderless Mascot Geometry (1:1 Port of Android BotAvatarZoo.kt)

public struct BotAvatarGeometryPair: @unchecked Sendable {
    public let bodyCGPath: CGPath
    public let eyesCGPath: CGPath
    public let bodyPath: Path
    public let eyesPath: Path
    public let leftEyePath: Path
    public let rightEyePath: Path
    public let leftEyeCx: CGFloat
    public let rightEyeCx: CGFloat
    public let eyeCy: CGFloat
    public let eyeWidth: CGFloat
    public let eyeHeight: CGFloat

    fileprivate init(
        body: CGPath,
        eyes: CGPath,
        leftEye: CGPath,
        rightEye: CGPath,
        leftEyeCx: CGFloat,
        rightEyeCx: CGFloat,
        eyeCy: CGFloat,
        eyeWidth: CGFloat,
        eyeHeight: CGFloat
    ) {
        self.bodyCGPath = body
        self.eyesCGPath = eyes
        self.bodyPath = Path(body)
        self.eyesPath = Path(eyes)
        self.leftEyePath = Path(leftEye)
        self.rightEyePath = Path(rightEye)
        self.leftEyeCx = leftEyeCx
        self.rightEyeCx = rightEyeCx
        self.eyeCy = eyeCy
        self.eyeWidth = eyeWidth
        self.eyeHeight = eyeHeight
    }
}

public enum BotAvatarZooGeometry {
    private final class CacheBox: @unchecked Sendable {
        private let lock = NSLock()
        private var storage: [BotAvatarStyle: BotAvatarGeometryPair] = [:]

        func getOrBuild(_ style: BotAvatarStyle, builder: (BotAvatarStyle) -> BotAvatarGeometryPair) -> BotAvatarGeometryPair {
            lock.lock()
            if let hit = storage[style] {
                lock.unlock()
                return hit
            }
            lock.unlock()
            let built = builder(style)
            lock.lock()
            storage[style] = built
            lock.unlock()
            return built
        }
    }

    private static let cache = CacheBox()

    /// Returns the lazily cached `100 × 100` body and eye vector paths for the given animal mascot style.
    public static func paths(for style: BotAvatarStyle) -> BotAvatarGeometryPair {
        cache.getOrBuild(style) { Builder.build($0) }
    }

    private final class Builder {
        private var bodyPath: CGPath = CGMutablePath()
        private let eyesPath = CGMutablePath()
        private let leftEyePath = CGMutablePath()
        private let rightEyePath = CGMutablePath()
        private var leftEyeCx: CGFloat = 41.0
        private var rightEyeCx: CGFloat = 59.0
        private var eyeCy: CGFloat = 54.0
        private var eyeWidth: CGFloat = 7.6
        private var eyeHeight: CGFloat = 17.0

        static func build(_ style: BotAvatarStyle) -> BotAvatarGeometryPair {
            let builder = Builder()
            builder.buildGeometry(style)
            return BotAvatarGeometryPair(
                body: builder.bodyPath,
                eyes: builder.eyesPath,
                leftEye: builder.leftEyePath,
                rightEye: builder.rightEyePath,
                leftEyeCx: builder.leftEyeCx,
                rightEyeCx: builder.rightEyeCx,
                eyeCy: builder.eyeCy,
                eyeWidth: builder.eyeWidth,
                eyeHeight: builder.eyeHeight
            )
        }

        private func buildGeometry(_ style: BotAvatarStyle) {
            switch style {
            // Woodland
            case .KITSUNE_FOX: fox()
            case .MOCHI_BUNNY: bunny()
            case .SHIBA_INU: shiba()
            case .NEKO_CAT: cat()
            case .BAMBOO_PANDA: panda()
            case .RED_PANDA: redPanda()
            case .RACCOON_BANDIT: raccoon()
            case .TEDDY_BEAR: bear()
            case .KOALA_NAP: koala()
            case .CHIPMUNK_PUFF: chipmunk()

            // Ocean
            case .PENGUIN_PIP: penguin()
            case .BABY_SEAL: seal()
            case .SEA_OTTER: otter()
            case .ORCA_WHALE: orca()
            case .NARWHAL_STAR: narwhal()
            case .AXOLOTL_GILL: axolotl()
            case .PUFFER_ROUND: puffer()
            case .OCTO_TAKOYAKI: octopus()
            case .JELLY_FLOAT: jellyfish()
            case .DOLPHIN_WAVE: dolphin()

            // Sky
            case .WISE_OWL: owl()
            case .DUCKLING_QUACK: duckling()
            case .COCKATIEL_CREST: cockatiel()
            case .SWAN_CROWN: swan()
            case .TOUCAN_TROPIC: toucan()
            case .KIWI_BERRY: kiwi()
            case .BAT_ECHO: bat()
            case .HUMMING_ZIP: hummingbird()
            case .FLAMINGO_PINK: flamingo()
            case .CROW_SHADOW: crow()

            // Savanna
            case .CAPYBARA_ZEN: capybara()
            case .CORGI_LOAF: corgi()
            case .LOP_LAMB: lamb()
            case .HIGHLAND_CALF: calf()
            case .PIGLET_BOOP: piglet()
            case .GIRAFFE_SPOT: giraffe()
            case .LION_MANE: lion()
            case .ELEPHANT_TRUNK: elephant()
            case .FENNEC_RADAR: fennec()
            case .DEER_FAWN: deer()

            // Critters
            case .FROG_RIBBIT: frog()
            case .CHAMELEON_CURL: chameleon()
            case .TURTLE_SHELL: turtle()
            case .HONEY_BEE: bee()
            case .LADYBUG_DOT: ladybug()
            case .SNAIL_COZY: snail()
            case .BABY_DINO: dinosaur()
            case .TRICERA_HORN: triceratops()
            case .BABY_DRAGON: dragon()
            case .UNICORN_PUFF: unicorn()
            }
        }

        // MARK: Woodland

        private func fox() {
            merge { p in
                p.move(to: CGPoint(x: 50, y: 27))
                p.addCurve(to: CGPoint(x: 84, y: 56), control1: CGPoint(x: 71, y: 27), control2: CGPoint(x: 85, y: 42))
                p.addCurve(to: CGPoint(x: 59, y: 86), control1: CGPoint(x: 83, y: 71), control2: CGPoint(x: 70, y: 77))
                p.addCurve(to: CGPoint(x: 41, y: 86), control1: CGPoint(x: 54, y: 90), control2: CGPoint(x: 46, y: 90))
                p.addCurve(to: CGPoint(x: 16, y: 56), control1: CGPoint(x: 30, y: 77), control2: CGPoint(x: 17, y: 71))
                p.addCurve(to: CGPoint(x: 50, y: 27), control1: CGPoint(x: 15, y: 42), control2: CGPoint(x: 29, y: 27))
                p.closeSubpath()
            }
            polygons(0.19, 16, 42, 10, 9, 26, 14, 44, 33, 36, 50)
            polygons(0.18, 29, 50, 7, 59, 24, 68, 38, 61)
            eyes(55, height: 17.5)
        }

        private func bunny() {
            superellipse(50, 63, 39, 28, 2.5)
            capsules(33, 31, 17, 46, angle: -12)
            eyes(62, height: 18.5)
        }

        private func shiba() {
            superellipse(50, 57, 38, 33, 3.2)
            polygons(0.25, 15, 39, 19, 11, 27, 15, 43, 31, 36, 47)
            eyes(54)
        }

        private func cat() {
            superellipse(50, 57, 37, 32, 3.4)
            polygons(0.18, 15, 39, 14, 10, 42, 30, 36, 47)
            capsules(16, 60, 15, 8, angle: 13)
            capsules(17, 69, 13, 7, angle: -9)
            eyes(56, width: 7.2, height: 18.5)
        }

        private func panda() {
            merge { p in
                p.move(to: CGPoint(x: 50, y: 24))
                p.addCurve(to: CGPoint(x: 89, y: 60), control1: CGPoint(x: 72, y: 24), control2: CGPoint(x: 85, y: 40))
                p.addCurve(to: CGPoint(x: 50, y: 91), control1: CGPoint(x: 94, y: 80), control2: CGPoint(x: 76, y: 91))
                p.addCurve(to: CGPoint(x: 11, y: 60), control1: CGPoint(x: 24, y: 91), control2: CGPoint(x: 6, y: 80))
                p.addCurve(to: CGPoint(x: 50, y: 24), control1: CGPoint(x: 15, y: 40), control2: CGPoint(x: 28, y: 24))
                p.closeSubpath()
            }
            ovals(23, 27, 14, 14)
            capsule(53, 22, 10, 21, angle: 47)
            eyes(56, width: 8.2)
        }

        private func redPanda() {
            superellipse(50, 58, 35, 31, 2.5)
            polygons(0.31, 17, 44, 8, 16, 23, 10, 42, 31, 37, 48)
            capsules(21, 56, 27, 15, angle: -26)
            capsules(22, 65, 24, 13, angle: -27)
            eyes(54, height: 16.5)
        }

        private func raccoon() {
            superellipse(50, 58, 35, 31, 2.7)
            polygons(0.32, 17, 42, 14, 14, 24, 11, 44, 33, 36, 48)
            polygons(0.23, 34, 41, 9, 54, 18, 59, 7, 65, 17, 71, 27, 73, 39, 63)
            eyes(55, spacing: 19)
        }

        private func bear() {
            superellipse(50, 56, 37, 34, 2.55)
            ovals(23, 24, 14, 14)
            eyes(53, width: 8.2, height: 15.5)
        }

        private func koala() {
            oval(50, 56, 31, 32)
            polarBlob(24, 44, 17, 7, 1.2, 10, paired: true)
            eyes(54, spacing: 16, height: 16)
        }

        private func chipmunk() {
            oval(50, 49, 30, 32)
            ovals(28, 23, 10, 11)
            ovals(33, 65, 24, 24)
            eyes(53, spacing: 16.5, height: 15.5)
        }

        // MARK: Ocean

        private func penguin() {
            merge { p in
                p.move(to: CGPoint(x: 50, y: 8))
                p.addCurve(to: CGPoint(x: 84, y: 62), control1: CGPoint(x: 73, y: 8), control2: CGPoint(x: 84, y: 36))
                p.addCurve(to: CGPoint(x: 50, y: 92), control1: CGPoint(x: 84, y: 82), control2: CGPoint(x: 73, y: 92))
                p.addCurve(to: CGPoint(x: 16, y: 62), control1: CGPoint(x: 27, y: 92), control2: CGPoint(x: 16, y: 82))
                p.addCurve(to: CGPoint(x: 50, y: 8), control1: CGPoint(x: 16, y: 36), control2: CGPoint(x: 27, y: 8))
                p.closeSubpath()
            }
            capsules(19, 63, 13, 28, angle: 29)
            eyes(47)
        }

        private func seal() {
            superellipse(50, 54, 39, 30, 2.5)
            capsules(23, 75, 27, 14, angle: -24)
            eyes(52, spacing: 18.5, height: 18)
        }

        private func otter() {
            superellipse(50, 50, 32, 31, 3.5)
            ovals(19, 49, 9, 10)
            ovals(37, 70, 23, 16)
            eyes(50, height: 16.5)
        }

        private func orca() {
            superellipse(50, 58, 35, 30, 2.45)
            merge { p in
                p.move(to: CGPoint(x: 36, y: 35))
                p.addCurve(to: CGPoint(x: 60, y: 8), control1: CGPoint(x: 39, y: 21), control2: CGPoint(x: 53, y: 8))
                p.addCurve(to: CGPoint(x: 60, y: 28), control1: CGPoint(x: 65, y: 8), control2: CGPoint(x: 58, y: 19))
                p.addCurve(to: CGPoint(x: 66, y: 41), control1: CGPoint(x: 61, y: 34), control2: CGPoint(x: 64, y: 38))
                p.closeSubpath()
            }
            sweptFlippers()
            eyes(54, height: 17.5)
        }

        private func narwhal() {
            oval(50, 57, 36, 32)
            sweptFlippers()
            merge { p in
                p.move(to: CGPoint(x: 40, y: 38))
                p.addCurve(to: CGPoint(x: 48, y: 11), control1: CGPoint(x: 42, y: 28), control2: CGPoint(x: 46, y: 15))
                p.addCurve(to: CGPoint(x: 52, y: 11), control1: CGPoint(x: 49, y: 8), control2: CGPoint(x: 51, y: 8))
                p.addCurve(to: CGPoint(x: 60, y: 38), control1: CGPoint(x: 54, y: 15), control2: CGPoint(x: 58, y: 28))
                p.closeSubpath()
            }
            eyes(54, spacing: 18.5)
        }

        private func axolotl() {
            superellipse(50, 56, 32, 31, 3.15)
            capsules(22, 35, 32, 11, angle: 39)
            capsules(21, 51, 31, 11, angle: 7)
            capsules(21, 67, 29, 11, angle: -23)
            eyes(54, spacing: 17)
        }

        private func puffer() {
            polarBlob(50, 50, 36, 12, 4.2, -90)
            capsules(16, 62, 18, 11, angle: -25)
            eyes(49, spacing: 18, height: 16)
        }

        private func octopus() {
            merge { p in
                p.move(to: CGPoint(x: 50, y: 9))
                p.addCurve(to: CGPoint(x: 86, y: 56), control1: CGPoint(x: 73, y: 9), control2: CGPoint(x: 86, y: 31))
                p.addCurve(to: CGPoint(x: 50, y: 82), control1: CGPoint(x: 86, y: 73), control2: CGPoint(x: 77, y: 82))
                p.addCurve(to: CGPoint(x: 14, y: 56), control1: CGPoint(x: 23, y: 82), control2: CGPoint(x: 14, y: 73))
                p.addCurve(to: CGPoint(x: 50, y: 9), control1: CGPoint(x: 14, y: 31), control2: CGPoint(x: 27, y: 9))
                p.closeSubpath()
            }
            ovals(22, 75, 13, 12)
            ovals(41, 78, 11, 14)
            eyes(50, height: 18)
        }

        private func jellyfish() {
            dome(top: 9, bottom: 68, left: 9)
            capsules(28, 70, 11, 35)
            capsule(50, 74, 12, 36)
            eyes(43, spacing: 17.5, height: 17)
        }

        private func dolphin() {
            superellipse(50, 57, 34, 28, 2.7)
            merge { p in
                p.move(to: CGPoint(x: 33, y: 37))
                p.addCurve(to: CGPoint(x: 60, y: 13), control1: CGPoint(x: 37, y: 24), control2: CGPoint(x: 43, y: 14))
                p.addCurve(to: CGPoint(x: 69, y: 18), control1: CGPoint(x: 68, y: 12), control2: CGPoint(x: 73, y: 15))
                p.addCurve(to: CGPoint(x: 63, y: 36), control1: CGPoint(x: 59, y: 22), control2: CGPoint(x: 59, y: 28))
                p.closeSubpath()
            }
            capsules(20, 60, 25, 13, angle: -24)
            eyes(55, width: 7.2, height: 16.5)
        }

        // MARK: Sky

        private func owl() {
            superellipse(50, 55, 37, 35, 2.35)
            mergePair { p in
                p.move(to: CGPoint(x: 18, y: 45))
                p.addCurve(to: CGPoint(x: 14, y: 14), control1: CGPoint(x: 13, y: 37), control2: CGPoint(x: 11, y: 23))
                p.addCurve(to: CGPoint(x: 19, y: 14), control1: CGPoint(x: 15, y: 11), control2: CGPoint(x: 17, y: 11))
                p.addCurve(to: CGPoint(x: 43, y: 27), control1: CGPoint(x: 25, y: 22), control2: CGPoint(x: 30, y: 21))
                p.addCurve(to: CGPoint(x: 18, y: 45), control1: CGPoint(x: 36, y: 36), control2: CGPoint(x: 25, y: 42))
                p.closeSubpath()
            }
            capsules(20, 65, 17, 27, angle: -17)
            eyes(50, spacing: 18.5, height: 18.5)
        }

        private func duckling() {
            superellipse(50, 56, 34, 31, 2.45)
            merge { p in
                p.move(to: CGPoint(x: 41, y: 32))
                p.addCurve(to: CGPoint(x: 43, y: 12), control1: CGPoint(x: 34, y: 25), control2: CGPoint(x: 35, y: 14))
                p.addCurve(to: CGPoint(x: 47, y: 16), control1: CGPoint(x: 46, y: 11), control2: CGPoint(x: 49, y: 13))
                p.addCurve(to: CGPoint(x: 51, y: 24), control1: CGPoint(x: 45, y: 19), control2: CGPoint(x: 47, y: 23))
                p.addCurve(to: CGPoint(x: 63, y: 16), control1: CGPoint(x: 51, y: 16), control2: CGPoint(x: 58, y: 13))
                p.addCurve(to: CGPoint(x: 63, y: 22), control1: CGPoint(x: 67, y: 18), control2: CGPoint(x: 66, y: 21))
                p.addCurve(to: CGPoint(x: 61, y: 33), control1: CGPoint(x: 59, y: 24), control2: CGPoint(x: 60, y: 28))
                p.closeSubpath()
            }
            capsules(20, 65, 24, 13, angle: 28)
            eyes(53, width: 8.0)
        }

        private func cockatiel() {
            oval(50, 56, 33, 33)
            merge { p in
                p.move(to: CGPoint(x: 39, y: 33))
                p.addCurve(to: CGPoint(x: 53, y: 8), control1: CGPoint(x: 38, y: 20), control2: CGPoint(x: 42, y: 10))
                p.addCurve(to: CGPoint(x: 62, y: 14), control1: CGPoint(x: 59, y: 7), control2: CGPoint(x: 65, y: 11))
                p.addCurve(to: CGPoint(x: 57, y: 31), control1: CGPoint(x: 53, y: 15), control2: CGPoint(x: 52, y: 22))
                p.closeSubpath()
            }
            capsules(20, 59, 24, 14, angle: -30)
            capsules(25, 67, 21, 13, angle: -25)
            eyes(51, spacing: 17.5, height: 18)
        }

        private func swan() {
            superellipse(50, 55, 32, 33, 2.3)
            polygon(0.22, 31, 34, 30, 17, 41, 23, 50, 10, 59, 23, 70, 17, 69, 34)
            capsules(20, 57, 24, 12, angle: 39)
            capsules(23, 66, 23, 12, angle: 35)
            capsules(28, 73, 19, 12, angle: 37)
            eyes(51, width: 7.2, height: 18)
        }

        private func toucan() {
            superellipse(50, 57, 33, 31, 2.6)
            merge { p in
                p.move(to: CGPoint(x: 34, y: 34))
                p.addCurve(to: CGPoint(x: 76, y: 12), control1: CGPoint(x: 41, y: 16), control2: CGPoint(x: 60, y: 9))
                p.addCurve(to: CGPoint(x: 78, y: 18), control1: CGPoint(x: 82, y: 13), control2: CGPoint(x: 83, y: 16))
                p.addCurve(to: CGPoint(x: 64, y: 36), control1: CGPoint(x: 65, y: 22), control2: CGPoint(x: 65, y: 31))
                p.closeSubpath()
            }
            mergePair { p in
                p.move(to: CGPoint(x: 26, y: 63))
                p.addCurve(to: CGPoint(x: 9, y: 60), control1: CGPoint(x: 18, y: 60), control2: CGPoint(x: 10, y: 56))
                p.addCurve(to: CGPoint(x: 35, y: 78), control1: CGPoint(x: 9, y: 67), control2: CGPoint(x: 23, y: 77))
                p.closeSubpath()
            }
            eyes(52, spacing: 18.5, width: 7.2)
        }

        private func kiwi() {
            merge { p in
                p.move(to: CGPoint(x: 50, y: 25))
                p.addCurve(to: CGPoint(x: 87, y: 65), control1: CGPoint(x: 69, y: 25), control2: CGPoint(x: 84, y: 48))
                p.addCurve(to: CGPoint(x: 50, y: 91), control1: CGPoint(x: 91, y: 82), control2: CGPoint(x: 76, y: 91))
                p.addCurve(to: CGPoint(x: 13, y: 65), control1: CGPoint(x: 24, y: 91), control2: CGPoint(x: 9, y: 82))
                p.addCurve(to: CGPoint(x: 50, y: 25), control1: CGPoint(x: 16, y: 48), control2: CGPoint(x: 31, y: 25))
                p.closeSubpath()
            }
            merge { p in
                p.move(to: CGPoint(x: 46, y: 31))
                p.addCurve(to: CGPoint(x: 32, y: 17), control1: CGPoint(x: 46, y: 22), control2: CGPoint(x: 40, y: 18))
                p.addCurve(to: CGPoint(x: 34, y: 12), control1: CGPoint(x: 27, y: 16), control2: CGPoint(x: 29, y: 12))
                p.addCurve(to: CGPoint(x: 54, y: 31), control1: CGPoint(x: 45, y: 11), control2: CGPoint(x: 54, y: 20))
                p.closeSubpath()
            }
            eyes(56, spacing: 16, height: 15.5)
        }

        private func bat() {
            superellipse(50, 57, 27, 29, 2.7)
            polygons(0.20, 23, 43, 20, 10, 31, 16, 44, 34, 37, 46)
            batWings()
            eyes(55, spacing: 16.5, height: 16.5)
        }

        private func hummingbird() {
            oval(50, 53, 27, 31)
            mergePair { p in
                p.move(to: CGPoint(x: 30, y: 62))
                p.addCurve(to: CGPoint(x: 8, y: 22), control1: CGPoint(x: 15, y: 51), control2: CGPoint(x: 10, y: 34))
                p.addCurve(to: CGPoint(x: 15, y: 20), control1: CGPoint(x: 7, y: 17), control2: CGPoint(x: 11, y: 17))
                p.addCurve(to: CGPoint(x: 47, y: 56), control1: CGPoint(x: 32, y: 29), control2: CGPoint(x: 42, y: 42))
                p.closeSubpath()
            }
            polygon(0.28, 34, 75, 66, 75, 66, 88, 55, 86, 50, 92, 45, 86, 34, 88)
            eyes(48, width: 7.2, height: 17.5)
        }

        private func flamingo() {
            oval(50, 55, 31, 32)
            merge { p in
                p.move(to: CGPoint(x: 43, y: 35))
                p.addCurve(to: CGPoint(x: 39, y: 15), control1: CGPoint(x: 45, y: 27), control2: CGPoint(x: 35, y: 24))
                p.addCurve(to: CGPoint(x: 62, y: 10), control1: CGPoint(x: 42, y: 7), control2: CGPoint(x: 53, y: 7))
                p.addCurve(to: CGPoint(x: 60, y: 15), control1: CGPoint(x: 66, y: 12), control2: CGPoint(x: 64, y: 15))
                p.addCurve(to: CGPoint(x: 51, y: 22), control1: CGPoint(x: 52, y: 14), control2: CGPoint(x: 47, y: 17))
                p.addCurve(to: CGPoint(x: 57, y: 36), control1: CGPoint(x: 56, y: 27), control2: CGPoint(x: 59, y: 29))
                p.closeSubpath()
            }
            mergePair { p in
                p.move(to: CGPoint(x: 31, y: 52))
                p.addCurve(to: CGPoint(x: 11, y: 51), control1: CGPoint(x: 23, y: 56), control2: CGPoint(x: 15, y: 55))
                p.addCurve(to: CGPoint(x: 16, y: 63), control1: CGPoint(x: 7, y: 50), control2: CGPoint(x: 9, y: 59))
                p.addCurve(to: CGPoint(x: 23, y: 73), control1: CGPoint(x: 8, y: 61), control2: CGPoint(x: 13, y: 70))
                p.addCurve(to: CGPoint(x: 36, y: 74), control1: CGPoint(x: 27, y: 75), control2: CGPoint(x: 32, y: 76))
                p.closeSubpath()
            }
            eyes(50, width: 7.2, height: 18.5)
        }

        private func crow() {
            superellipse(50, 55, 32, 34, 2.6)
            polygon(0.25, 27, 35, 31, 15, 42, 20, 47, 8, 56, 19, 69, 13, 69, 36)
            mergePair { p in
                p.move(to: CGPoint(x: 35, y: 52))
                p.addCurve(to: CGPoint(x: 10, y: 76), control1: CGPoint(x: 24, y: 61), control2: CGPoint(x: 18, y: 71))
                p.addCurve(to: CGPoint(x: 44, y: 84), control1: CGPoint(x: 5, y: 82), control2: CGPoint(x: 27, y: 88))
                p.closeSubpath()
            }
            eyes(51, spacing: 19, height: 18.5)
        }

        // MARK: Savanna

        private func capybara() {
            superellipse(50, 57, 39, 29, 4.5)
            ovals(23, 32, 10, 11)
            oval(50, 22, 13, 13)
            eyes(56, height: 15.5)
        }

        private func corgi() {
            superellipse(50, 62, 40, 27, 3.1)
            mergePair { p in
                p.move(to: CGPoint(x: 17, y: 54))
                p.addCurve(to: CGPoint(x: 15, y: 11), control1: CGPoint(x: 9, y: 43), control2: CGPoint(x: 9, y: 19))
                p.addCurve(to: CGPoint(x: 32, y: 20), control1: CGPoint(x: 19, y: 5), control2: CGPoint(x: 27, y: 14))
                p.addCurve(to: CGPoint(x: 46, y: 48), control1: CGPoint(x: 40, y: 29), control2: CGPoint(x: 44, y: 40))
                p.closeSubpath()
            }
            eyes(60, spacing: 19, height: 17.5)
        }

        private func lamb() {
            superellipse(50, 57, 32, 32, 2.5)
            polarBlob(50, 44, 30, 9, 5.5, -90)
            capsules(19, 52, 24, 14, angle: -28)
            eyes(54, spacing: 17, height: 16)
        }

        private func calf() {
            superellipse(50, 59, 33, 31, 3.1)
            mergePair { p in
                p.move(to: CGPoint(x: 36, y: 46))
                p.addCurve(to: CGPoint(x: 18, y: 13), control1: CGPoint(x: 15, y: 45), control2: CGPoint(x: 11, y: 26))
                p.addCurve(to: CGPoint(x: 23, y: 14), control1: CGPoint(x: 20, y: 9), control2: CGPoint(x: 23, y: 10))
                p.addCurve(to: CGPoint(x: 40, y: 31), control1: CGPoint(x: 23, y: 26), control2: CGPoint(x: 27, y: 30))
                p.closeSubpath()
            }
            capsules(19, 51, 22, 12, angle: 17)
            eyes(55, width: 8.0)
        }

        private func piglet() {
            superellipse(50, 55, 38, 34, 2.25)
            mergePair { p in
                p.move(to: CGPoint(x: 20, y: 48))
                p.addCurve(to: CGPoint(x: 12, y: 16), control1: CGPoint(x: 12, y: 41), control2: CGPoint(x: 7, y: 19))
                p.addCurve(to: CGPoint(x: 43, y: 28), control1: CGPoint(x: 19, y: 10), control2: CGPoint(x: 37, y: 18))
                p.addCurve(to: CGPoint(x: 35, y: 35), control1: CGPoint(x: 46, y: 32), control2: CGPoint(x: 41, y: 36))
                p.addCurve(to: CGPoint(x: 20, y: 48), control1: CGPoint(x: 29, y: 34), control2: CGPoint(x: 27, y: 47))
                p.closeSubpath()
            }
            eyes(55, spacing: 16, width: 8.0, height: 15)
        }

        private func giraffe() {
            superellipse(50, 60, 33, 30, 2.65)
            capsules(37, 29, 10, 30, angle: -6)
            ovals(36, 16, 8, 8)
            capsules(20, 43, 25, 13, angle: 27)
            eyes(58, spacing: 16)
        }

        private func lion() {
            polarBlob(50, 50, 36.5, 10, 5.5, -90)
            eyes(50, spacing: 19.5, height: 18.5)
        }

        private func elephant() {
            superellipse(50, 51, 30, 33, 2.5)
            mergePair { p in
                p.move(to: CGPoint(x: 35, y: 31))
                p.addCurve(to: CGPoint(x: 8, y: 39), control1: CGPoint(x: 24, y: 20), control2: CGPoint(x: 9, y: 23))
                p.addCurve(to: CGPoint(x: 11, y: 51), control1: CGPoint(x: 7, y: 46), control2: CGPoint(x: 13, y: 47))
                p.addCurve(to: CGPoint(x: 15, y: 64), control1: CGPoint(x: 8, y: 55), control2: CGPoint(x: 10, y: 63))
                p.addCurve(to: CGPoint(x: 39, y: 68), control1: CGPoint(x: 15, y: 77), control2: CGPoint(x: 30, y: 81))
                p.closeSubpath()
            }
            capsule(50, 80, 15, 24)
            eyes(48, spacing: 18, height: 17)
        }

        private func fennec() {
            merge { p in
                p.move(to: CGPoint(x: 50, y: 38))
                p.addCurve(to: CGPoint(x: 74, y: 73), control1: CGPoint(x: 75, y: 38), control2: CGPoint(x: 80, y: 56))
                p.addCurve(to: CGPoint(x: 50, y: 89), control1: CGPoint(x: 70, y: 83), control2: CGPoint(x: 58, y: 89))
                p.addCurve(to: CGPoint(x: 26, y: 73), control1: CGPoint(x: 42, y: 89), control2: CGPoint(x: 30, y: 83))
                p.addCurve(to: CGPoint(x: 50, y: 38), control1: CGPoint(x: 20, y: 56), control2: CGPoint(x: 25, y: 38))
                p.closeSubpath()
            }
            mergePair { p in
                p.move(to: CGPoint(x: 28, y: 63))
                p.addCurve(to: CGPoint(x: 11, y: 12), control1: CGPoint(x: 10, y: 49), control2: CGPoint(x: 6, y: 24))
                p.addCurve(to: CGPoint(x: 22, y: 11), control1: CGPoint(x: 13, y: 6), control2: CGPoint(x: 16, y: 7))
                p.addCurve(to: CGPoint(x: 45, y: 55), control1: CGPoint(x: 41, y: 23), control2: CGPoint(x: 50, y: 40))
                p.closeSubpath()
            }
            eyes(61, spacing: 15.5, width: 7.0, height: 17)
        }

        private func deer() {
            oval(50, 61, 33, 29)
            capsules(22, 46, 27, 13, angle: 17)
            capsules(34, 29, 8, 39, angle: -14)
            capsules(27, 23, 8, 24, angle: -36)
            capsules(37, 21, 8, 24, angle: 18)
            eyes(58, spacing: 16.5, height: 16.5)
        }

        // MARK: Critters

        private func frog() {
            superellipse(50, 59, 41, 30, 2.65)
            ovals(31, 31, 17, 17)
            eyes(50, spacing: 19.5, width: 8.2, height: 15)
        }

        private func chameleon() {
            superellipse(46, 56, 34, 29, 2.5)
            merge { p in
                p.move(to: CGPoint(x: 28, y: 37))
                p.addCurve(to: CGPoint(x: 53, y: 9), control1: CGPoint(x: 32, y: 22), control2: CGPoint(x: 41, y: 14))
                p.addCurve(to: CGPoint(x: 58, y: 15), control1: CGPoint(x: 57, y: 8), control2: CGPoint(x: 59, y: 10))
                p.addCurve(to: CGPoint(x: 68, y: 38), control1: CGPoint(x: 57, y: 25), control2: CGPoint(x: 63, y: 31))
                p.closeSubpath()
            }
            merge { p in
                p.move(to: CGPoint(x: 62, y: 62))
                p.addCurve(to: CGPoint(x: 90, y: 64), control1: CGPoint(x: 66, y: 52), control2: CGPoint(x: 84, y: 49))
                p.addCurve(to: CGPoint(x: 65, y: 90), control1: CGPoint(x: 98, y: 83), control2: CGPoint(x: 80, y: 96))
                p.addCurve(to: CGPoint(x: 50, y: 81), control1: CGPoint(x: 60, y: 88), control2: CGPoint(x: 53, y: 84))
                p.closeSubpath()
            }
            subtract { p in
                p.move(to: CGPoint(x: 79, y: 61))
                p.addCurve(to: CGPoint(x: 83, y: 77), control1: CGPoint(x: 86, y: 61), control2: CGPoint(x: 88, y: 71))
                p.addCurve(to: CGPoint(x: 72, y: 77), control1: CGPoint(x: 80, y: 80), control2: CGPoint(x: 74, y: 81))
                p.addCurve(to: CGPoint(x: 78, y: 70), control1: CGPoint(x: 70, y: 73), control2: CGPoint(x: 74, y: 68))
                p.addCurve(to: CGPoint(x: 78, y: 66), control1: CGPoint(x: 81, y: 71), control2: CGPoint(x: 82, y: 67))
                p.addCurve(to: CGPoint(x: 79, y: 61), control1: CGPoint(x: 75, y: 65), control2: CGPoint(x: 76, y: 61))
                p.closeSubpath()
            }
            eyes(52, spacing: 17, height: 16, centerX: 46)
        }

        private func turtle() {
            dome(top: 11, bottom: 63, left: 8)
            superellipse(50, 61, 32, 29, 2.8)
            capsules(22, 74, 24, 13, angle: -24)
            eyes(55, width: 8.0, height: 16.5)
        }

        private func bee() {
            oval(50, 57, 33, 33)
            mergePair { p in
                p.move(to: CGPoint(x: 31, y: 34))
                p.addCurve(to: CGPoint(x: 26, y: 17), control1: CGPoint(x: 29, y: 29), control2: CGPoint(x: 31, y: 21))
                p.addQuadCurve(to: CGPoint(x: 26, y: 11), control: CGPoint(x: 22, y: 13))
                p.addCurve(to: CGPoint(x: 39, y: 34), control1: CGPoint(x: 36, y: 10), control2: CGPoint(x: 40, y: 24))
                p.closeSubpath()
            }
            ovals(24, 15, 7, 7)
            capsules(19, 55, 19, 27, angle: -40)
            eyes(53, spacing: 16.5)
        }

        private func ladybug() {
            dome(top: 23, bottom: 91, left: 10)
            capsules(34, 24, 8, 22, angle: -29)
            ovals(29, 15, 6, 6)
            subtract { p in
                addRoundedPolygon(to: p, rounding: 0.34, points: [44, 94, 48, 81, 52, 81, 56, 94])
            }
            eyes(53, spacing: 17.5, height: 16.5)
        }

        private func snail() {
            superellipse(44, 61, 35, 26, 2.6)
            oval(70, 62, 22, 24)
            capsule(29, 33, 10, 35)
            capsule(58, 30, 10, 38)
            oval(29, 18, 9, 9)
            oval(58, 14, 8, 8)
            eyes(56, spacing: 16.5, height: 16, centerX: 45)
        }

        private func dinosaur() {
            superellipse(50, 57, 38, 32, 2.7)
            capsule(50, 23, 17, 30)
            capsules(30, 26, 14, 27, angle: -24)
            capsules(18, 38, 12, 23, angle: -45)
            eyes(55, height: 17.5)
        }

        private func triceratops() {
            polarBlob(50, 53, 38, 7, 4.5, -90)
            polygons(0.32, 23, 43, 19, 11, 26, 11, 40, 37)
            polygon(0.40, 41, 28, 47, 8, 53, 8, 59, 28)
            eyes(53, spacing: 18.5, width: 8.0, height: 17)
        }

        private func dragon() {
            superellipse(50, 57, 30, 33, 3.3)
            mergePair { p in
                p.move(to: CGPoint(x: 23, y: 42))
                p.addCurve(to: CGPoint(x: 27, y: 11), control1: CGPoint(x: 15, y: 33), control2: CGPoint(x: 18, y: 18))
                p.addCurve(to: CGPoint(x: 33, y: 15), control1: CGPoint(x: 32, y: 7), control2: CGPoint(x: 36, y: 10))
                p.addCurve(to: CGPoint(x: 41, y: 33), control1: CGPoint(x: 29, y: 24), control2: CGPoint(x: 35, y: 29))
                p.closeSubpath()
            }
            mergePair { p in
                p.move(to: CGPoint(x: 30, y: 48))
                p.addCurve(to: CGPoint(x: 11, y: 36), control1: CGPoint(x: 22, y: 46), control2: CGPoint(x: 15, y: 38))
                p.addCurve(to: CGPoint(x: 11, y: 57), control1: CGPoint(x: 7, y: 34), control2: CGPoint(x: 7, y: 47))
                p.addCurve(to: CGPoint(x: 18, y: 64), control1: CGPoint(x: 14, y: 55), control2: CGPoint(x: 18, y: 59))
                p.addCurve(to: CGPoint(x: 26, y: 70), control1: CGPoint(x: 22, y: 61), control2: CGPoint(x: 26, y: 64))
                p.addLine(to: CGPoint(x: 35, y: 64))
                p.closeSubpath()
            }
            eyes(54, spacing: 17.5)
        }

        private func unicorn() {
            superellipse(50, 59, 38, 31, 2.45)
            polygons(0.30, 16, 43, 17, 21, 23, 18, 42, 34)
            merge { p in
                p.move(to: CGPoint(x: 38, y: 37))
                p.addCurve(to: CGPoint(x: 47, y: 11), control1: CGPoint(x: 41, y: 28), control2: CGPoint(x: 44, y: 17))
                p.addCurve(to: CGPoint(x: 53, y: 11), control1: CGPoint(x: 49, y: 7), control2: CGPoint(x: 51, y: 7))
                p.addCurve(to: CGPoint(x: 62, y: 37), control1: CGPoint(x: 56, y: 17), control2: CGPoint(x: 59, y: 28))
                p.closeSubpath()
            }
            eyes(56, spacing: 18, height: 18)
        }

        // MARK: Shared Composite Parts

        private func sweptFlippers() {
            mergePair { p in
                p.move(to: CGPoint(x: 25, y: 54))
                p.addCurve(to: CGPoint(x: 9, y: 70), control1: CGPoint(x: 21, y: 61), control2: CGPoint(x: 13, y: 67))
                p.addCurve(to: CGPoint(x: 20, y: 76), control1: CGPoint(x: 4, y: 74), control2: CGPoint(x: 12, y: 77))
                p.addCurve(to: CGPoint(x: 35, y: 63), control1: CGPoint(x: 28, y: 75), control2: CGPoint(x: 33, y: 69))
                p.closeSubpath()
            }
        }

        private func batWings() {
            mergePair { p in
                p.move(to: CGPoint(x: 31, y: 50))
                p.addCurve(to: CGPoint(x: 11, y: 34), control1: CGPoint(x: 22, y: 50), control2: CGPoint(x: 15, y: 42))
                p.addCurve(to: CGPoint(x: 7, y: 38), control1: CGPoint(x: 10, y: 31), control2: CGPoint(x: 7, y: 33))
                p.addCurve(to: CGPoint(x: 11, y: 70), control1: CGPoint(x: 6, y: 48), control2: CGPoint(x: 8, y: 61))
                p.addCurve(to: CGPoint(x: 24, y: 74), control1: CGPoint(x: 16, y: 61), control2: CGPoint(x: 21, y: 64))
                p.addCurve(to: CGPoint(x: 37, y: 73), control1: CGPoint(x: 28, y: 67), control2: CGPoint(x: 32, y: 70))
                p.closeSubpath()
            }
        }

        private func dome(top: CGFloat, bottom: CGFloat, left: CGFloat) {
            merge { p in
                let mid = top + (bottom - top) * 0.78
                p.move(to: CGPoint(x: 50, y: top))
                p.addCurve(to: CGPoint(x: 100 - left, y: bottom - 11), control1: CGPoint(x: 76, y: top), control2: CGPoint(x: 100 - left, y: mid))
                p.addCurve(to: CGPoint(x: 50, y: bottom), control1: CGPoint(x: 100 - left, y: bottom), control2: CGPoint(x: 76, y: bottom))
                p.addCurve(to: CGPoint(x: left, y: bottom - 11), control1: CGPoint(x: 24, y: bottom), control2: CGPoint(x: left, y: bottom))
                p.addCurve(to: CGPoint(x: 50, y: top), control1: CGPoint(x: left, y: mid), control2: CGPoint(x: 24, y: top))
                p.closeSubpath()
            }
        }

        // MARK: Geometric Primitives & CSG Union / Difference

        private func oval(_ cx: CGFloat, _ cy: CGFloat, _ rx: CGFloat, _ ry: CGFloat) {
            merge { p in
                p.addEllipse(in: CGRect(x: cx - rx, y: cy - ry, width: rx * 2, height: ry * 2))
            }
        }

        private func ovals(_ cx: CGFloat, _ cy: CGFloat, _ rx: CGFloat, _ ry: CGFloat) {
            mergePair { p in
                p.addEllipse(in: CGRect(x: cx - rx, y: cy - ry, width: rx * 2, height: ry * 2))
            }
        }

        private func capsule(_ cx: CGFloat, _ cy: CGFloat, _ width: CGFloat, _ height: CGFloat, angle: CGFloat = 0) {
            mergePart(buildCapsule(cx: cx, cy: cy, width: width, height: height, angle: angle), paired: false)
        }

        private func capsules(_ cx: CGFloat, _ cy: CGFloat, _ width: CGFloat, _ height: CGFloat, angle: CGFloat = 0) {
            mergePart(buildCapsule(cx: cx, cy: cy, width: width, height: height, angle: angle), paired: true)
        }

        private func buildCapsule(cx: CGFloat, cy: CGFloat, width: CGFloat, height: CGFloat, angle: CGFloat) -> CGPath {
            let p = CGMutablePath()
            addCapsule(to: p, cx: cx, cy: cy, width: width, height: height)
            guard angle != 0 else { return p }
            let rad = angle * .pi / 180.0
            let c = cos(rad)
            let s = sin(rad)
            var rot = CGAffineTransform(
                a: c, b: s,
                c: -s, d: c,
                tx: cx - cx * c + cy * s,
                ty: cy - cx * s - cy * c
            )
            return p.copy(using: &rot) ?? p
        }

        private func eyes(
            _ cy: CGFloat,
            spacing: CGFloat = 18.0,
            width: CGFloat = 7.6,
            height: CGFloat = 17.0,
            centerX: CGFloat = 50.0
        ) {
            let offset = spacing * 0.5
            leftEyeCx = centerX - offset
            rightEyeCx = centerX + offset
            eyeCy = cy
            eyeWidth = width
            eyeHeight = height
            addCapsule(to: leftEyePath, cx: leftEyeCx, cy: cy, width: width, height: height)
            addCapsule(to: rightEyePath, cx: rightEyeCx, cy: cy, width: width, height: height)
            addCapsule(to: eyesPath, cx: leftEyeCx, cy: cy, width: width, height: height)
            addCapsule(to: eyesPath, cx: rightEyeCx, cy: cy, width: width, height: height)
        }

        private func addCapsule(to path: CGMutablePath, cx: CGFloat, cy: CGFloat, width: CGFloat, height: CGFloat) {
            let hw = width * 0.5
            let hh = height * 0.5
            let r = min(hw, hh)
            path.addRoundedRect(
                in: CGRect(x: cx - hw, y: cy - hh, width: width, height: height),
                cornerWidth: r,
                cornerHeight: r
            )
        }

        private func polygon(_ rounding: CGFloat, _ points: Int...) {
            merge { p in
                addRoundedPolygon(to: p, rounding: rounding, points: points)
            }
        }

        private func polygons(_ rounding: CGFloat, _ points: Int...) {
            mergePair { p in
                addRoundedPolygon(to: p, rounding: rounding, points: points)
            }
        }

        private func addRoundedPolygon(to path: CGMutablePath, rounding: CGFloat, points: [Int]) {
            let size = points.count
            guard size >= 6 else { return }
            var index = 0
            while index < size {
                let previous = (index + size - 2) % size
                let next = (index + 2) % size
                let x = CGFloat(points[index])
                let y = CGFloat(points[index + 1])
                let startX = x + (CGFloat(points[previous]) - x) * rounding
                let startY = y + (CGFloat(points[previous + 1]) - y) * rounding
                let endX = x + (CGFloat(points[next]) - x) * rounding
                let endY = y + (CGFloat(points[next + 1]) - y) * rounding
                if index == 0 {
                    path.move(to: CGPoint(x: startX, y: startY))
                } else {
                    path.addLine(to: CGPoint(x: startX, y: startY))
                }
                path.addQuadCurve(to: CGPoint(x: endX, y: endY), control: CGPoint(x: x, y: y))
                index += 2
            }
            path.closeSubpath()
        }

        private func superellipse(_ cx: CGFloat, _ cy: CGFloat, _ rx: CGFloat, _ ry: CGFloat, _ exponent: Double) {
            merge { p in
                let power = 2.0 / exponent
                addSmoothClosedCurve(to: p, count: 48) { theta in
                    let x = cos(theta)
                    let y = sin(theta)
                    let sx: Double = x == 0 ? 0 : (x < 0 ? -1 : 1)
                    let sy: Double = y == 0 ? 0 : (y < 0 ? -1 : 1)
                    return CGPoint(
                        x: cx + rx * CGFloat(sx * pow(abs(x), power)),
                        y: cy + ry * CGFloat(sy * pow(abs(y), power))
                    )
                }
            }
        }

        private func polarBlob(
            _ cx: CGFloat,
            _ cy: CGFloat,
            _ radius: CGFloat,
            _ lobes: Int,
            _ depth: CGFloat,
            _ phaseDegrees: Double,
            paired: Bool = false
        ) {
            let part = CGMutablePath()
            let phase = phaseDegrees * .pi / 180.0
            addSmoothClosedCurve(to: part, count: lobes * 8) { theta in
                let angle = theta + phase
                let distance = radius + depth * CGFloat(cos(theta * Double(lobes)))
                return CGPoint(
                    x: cx + distance * CGFloat(cos(angle)),
                    y: cy + distance * CGFloat(sin(angle))
                )
            }
            mergePart(part, paired: paired)
        }

        /// Interpolates the sampled perimeter with closed Catmull–Rom cubics.
        private func addSmoothClosedCurve(to path: CGMutablePath, count: Int, sample: (Double) -> CGPoint) {
            guard count >= 3 else { return }
            let step = (2.0 * .pi) / Double(count)
            let pts = (0..<count).map { sample(Double($0) * step) }
            path.move(to: pts[0])
            for i in 0..<count {
                let prev = pts[(i + count - 1) % count]
                let cur = pts[i]
                let next = pts[(i + 1) % count]
                let following = pts[(i + 2) % count]
                let c1 = CGPoint(
                    x: cur.x + (next.x - prev.x) / 6.0,
                    y: cur.y + (next.y - prev.y) / 6.0
                )
                let c2 = CGPoint(
                    x: next.x - (following.x - cur.x) / 6.0,
                    y: next.y - (following.y - cur.y) / 6.0
                )
                path.addCurve(to: next, control1: c1, control2: c2)
            }
            path.closeSubpath()
        }

        private func merge(_ draw: (CGMutablePath) -> Void) {
            let p = CGMutablePath()
            draw(p)
            mergePart(p, paired: false)
        }

        private func mergePair(_ drawLeft: (CGMutablePath) -> Void) {
            let p = CGMutablePath()
            drawLeft(p)
            mergePart(p, paired: true)
        }

        private func mergePart(_ part: CGPath, paired: Bool) {
            bodyPath = bodyPath.isEmpty ? part : bodyPath.union(part, using: .winding)
            if paired {
                var mirror = CGAffineTransform(a: -1, b: 0, c: 0, d: 1, tx: 100, ty: 0)
                if let mirrored = part.copy(using: &mirror) {
                    bodyPath = bodyPath.union(mirrored, using: .winding)
                }
            }
        }

        private func subtract(_ drawCutout: (CGMutablePath) -> Void) {
            let cutout = CGMutablePath()
            drawCutout(cutout)
            bodyPath = bodyPath.subtracting(cutout, using: .winding)
        }
    }
}

// MARK: - Matte Color Adaptation (1:1 Port of Android BotAvatarDrawable.kt)

private struct BotMascotColors: @unchecked Sendable {
    let highlight: Color
    let base: Color
    let shade: Color
    let eyes: Color
    let bodyGradient: Gradient

    private static let cacheLock = NSLock()
    nonisolated(unsafe) private static var cache: [String: BotMascotColors] = [:]

    static func resolve(hex: String, isDark: Bool) -> BotMascotColors {
        let key = isDark ? "1|\(hex)" : "0|\(hex)"
        cacheLock.lock()
        if let hit = cache[key] {
            cacheLock.unlock()
            return hit
        }
        cacheLock.unlock()

        let rgb = parseHexRGB(hex)
        let luminance = relativeLuminance(rgb)
        let usePorcelain = isDark && luminance < 0.08

        let baseRGB: (Double, Double, Double) = {
            if usePorcelain {
                return (242.0, 244.0, 248.0) // #F2F4F8
            } else if isDark && luminance < 0.16 {
                return blend(rgb, (255.0, 255.0, 255.0), t: 0.20)
            } else if !isDark && luminance > 0.72 {
                return blend(rgb, (30.0, 41.0, 59.0), t: 0.22) // #1E293B
            } else {
                return rgb
            }
        }()

        let highlightRGB = blend(baseRGB, (255.0, 255.0, 255.0), t: 0.16)
        let shadeRGB = blend(baseRGB, (9.0, 11.0, 20.0), t: 0.18) // #090B14

        let highlightColor = srgb(highlightRGB)
        let baseColor = srgb(baseRGB)
        let shadeColor = srgb(shadeRGB)
        let resolved = BotMascotColors(
            highlight: highlightColor,
            base: baseColor,
            shade: shadeColor,
            eyes: usePorcelain ? Color(hex: "#15171E") : .white,
            bodyGradient: Gradient(stops: [
                .init(color: highlightColor, location: 0.0),
                .init(color: baseColor, location: 0.62),
                .init(color: shadeColor, location: 1.0)
            ])
        )
        cacheLock.lock()
        if cache.count > 256 { cache.removeAll(keepingCapacity: true) }
        cache[key] = resolved
        cacheLock.unlock()
        return resolved
    }

    private static func parseHexRGB(_ hex: String) -> (Double, Double, Double) {
        var val: UInt64 = 0
        var digits = 0
        for byte in hex.utf8 {
            let d: UInt64
            if byte >= 48 && byte <= 57 { d = UInt64(byte - 48) }
            else if byte >= 65 && byte <= 70 { d = UInt64(byte - 55) }
            else if byte >= 97 && byte <= 102 { d = UInt64(byte - 87) }
            else { continue }
            val = (val &<< 4) | d
            digits += 1
            if digits == 8 { break }
        }
        let r = Double((val >> 16) & 0xFF)
        let g = Double((val >> 8) & 0xFF)
        let b = Double(val & 0xFF)
        return (r, g, b)
    }

    private static func relativeLuminance(_ rgb: (Double, Double, Double)) -> Double {
        func linearize(_ channel: Double) -> Double {
            let c = channel / 255.0
            return c <= 0.03928 ? (c / 12.92) : pow((c + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * linearize(rgb.0) + 0.7152 * linearize(rgb.1) + 0.0722 * linearize(rgb.2)
    }

    private static func blend(_ a: (Double, Double, Double), _ b: (Double, Double, Double), t: Double) -> (Double, Double, Double) {
        (
            a.0 + (b.0 - a.0) * t,
            a.1 + (b.1 - a.1) * t,
            a.2 + (b.2 - a.2) * t
        )
    }

    private static func srgb(_ rgb: (Double, Double, Double)) -> Color {
        Color(.sRGB, red: rgb.0 / 255.0, green: rgb.1 / 255.0, blue: rgb.2 / 255.0, opacity: 1.0)
    }
}

// MARK: - SwiftUI Views

public struct BotAvatarBurstTrigger: Equatable, Sendable {
    public let id: Int
    public let action: BotAvatarAction
    public let durationSec: Double
    public let eyeOverride: BotAvatarEyeStyle?

    public init(id: Int, action: BotAvatarAction, durationSec: Double? = nil, eyeOverride: BotAvatarEyeStyle? = nil) {
        self.id = id
        self.action = action
        self.durationSec = durationSec ?? action.naturalCycleSec
        self.eyeOverride = eyeOverride
    }
}

public struct BotAvatarPunctuationPulse: Equatable, Sendable {
    public let id: Int
    public let char: Character

    public init(id: Int, char: Character) {
        self.id = id
        self.char = char
    }
}

/// Borderless matte vinyl animal mascot avatar with 54-action × 10-eye composable choreography, matching Android 1:1.
public struct BotAvatarView: View {
    @Environment(\.miloPalette) private var palette
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.controlActiveState) private var controlActiveState
    public let style: BotAvatarStyle
    public let color: String
    public var size: CGFloat = 42
    public var mood: BotAvatarMood = .idle
    public var liveAction: String? = nil
    public var liveEye: String? = nil
    public var phaseSeed: String? = nil
    public var compactReadabilityBoost: Bool = false
    public var burstTrigger: BotAvatarBurstTrigger? = nil
    public var punctuationPulse: BotAvatarPunctuationPulse? = nil
    public var onPokeAction: ((BotAvatarAction) -> Void)? = nil

    private final class HeldPoseBox {
        var pose: BotAvatarPose = .neutral
        var hasValue: Bool = false
    }

    @State private var motion = BotAvatarMotionState()
    @State private var heldPoseBox = HeldPoseBox()
    @State private var isBurstTimelineActive = false
    @State private var burstSleepTask: Task<Void, Never>?
    @State private var lastConsumedBurstId: Int? = nil

    public init(
        style: BotAvatarStyle,
        color: String,
        size: CGFloat = 42,
        mood: BotAvatarMood = .idle,
        liveAction: String? = nil,
        liveEye: String? = nil,
        phaseSeed: String? = nil,
        compactReadabilityBoost: Bool = false,
        burstTrigger: BotAvatarBurstTrigger? = nil,
        punctuationPulse: BotAvatarPunctuationPulse? = nil,
        onPokeAction: ((BotAvatarAction) -> Void)? = nil
    ) {
        self.style = style
        self.color = color
        self.size = size
        self.mood = mood
        self.liveAction = liveAction
        self.liveEye = liveEye
        self.phaseSeed = phaseSeed
        self.compactReadabilityBoost = compactReadabilityBoost
        self.burstTrigger = burstTrigger
        self.punctuationPulse = punctuationPulse
        self.onPokeAction = onPokeAction
    }

    private var resolvedDirectAction: BotAvatarAction? {
        BotAvatarAction.fromWireKey(liveAction)
    }

    private var resolvedDirectEye: BotAvatarEyeStyle? {
        BotAvatarEyeStyle.fromWireKey(liveEye)
    }

    public var body: some View {
        let geometry = BotAvatarZooGeometry.paths(for: style)
        let colors = BotMascotColors.resolve(hex: color, isDark: palette.isDark)
        let isPassiveIdleOnly = mood == .aliveIdle && resolvedDirectAction == nil && !isBurstTimelineActive
        let shouldAnimate = !reduceMotion
            && controlActiveState != .inactive
            && (mood != .idle || resolvedDirectAction != nil || isBurstTimelineActive)
            && (!isPassiveIdleOnly || controlActiveState == .key)
        // Drive all animating mascots at native ProMotion 120Hz DisplayLink cadence
        // (zero 30Hz/60Hz throttling); pauses to 0Hz whenever inactive or idle.
        Group {
            if !shouldAnimate {
                renderMascot(geometry: geometry, colors: colors, pose: .neutral)
            } else {
                TimelineView(.animation(minimumInterval: nil)) { context in
                    let pose: BotAvatarPose = {
                        if isPassiveIdleOnly && MiloScrollActivityTracker.shared.isScrolling, heldPoseBox.hasValue {
                            return heldPoseBox.pose
                        }
                        let sampled = sampleCurrentPose(at: context.date)
                        heldPoseBox.pose = sampled
                        heldPoseBox.hasValue = true
                        return sampled
                    }()
                    renderMascot(geometry: geometry, colors: colors, pose: pose)
                }
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(onPokeAction == nil)
        .onAppear {
            motion.applyPhaseSeed(phaseSeed)
            motion.syncLiveExpression(action: resolvedDirectAction, eye: resolvedDirectEye)
            motion.syncMood(mood)
            consumeBurstIfNeeded(burstTrigger)
        }
        .onChange(of: shouldAnimate) { _, animating in
            if !animating {
                motion.resetAfterPause()
            }
        }
        .onChange(of: mood) { _, newMood in
            motion.syncMood(newMood)
            if newMood == .idle && resolvedDirectAction == nil && !reduceMotion && motion.isActivelyAnimating {
                keepTimelineAwake(for: 0.45)
            }
        }
        .onChange(of: phaseSeed) { _, newSeed in
            motion.applyPhaseSeed(newSeed)
        }
        .onChange(of: liveAction) { _, _ in
            motion.syncLiveExpression(action: resolvedDirectAction, eye: resolvedDirectEye)
            if mood == .idle && resolvedDirectAction == nil && !reduceMotion && motion.isActivelyAnimating {
                keepTimelineAwake(for: 0.45)
            }
        }
        .onChange(of: liveEye) { _, _ in
            motion.syncLiveExpression(action: resolvedDirectAction, eye: resolvedDirectEye)
        }
        .onChange(of: burstTrigger) { _, next in
            consumeBurstIfNeeded(next)
        }
        .onChange(of: punctuationPulse) { _, next in
            guard let next, !reduceMotion else { return }
            motion.pulseSpeechPunctuation(next.char)
        }
        .onDisappear {
            burstSleepTask?.cancel()
            burstSleepTask = nil
            motion.resetAfterPause()
        }
        .modifier(OptionalPokeModifier(enabled: onPokeAction != nil) {
            guard !reduceMotion else { return }
            let chosen = motion.triggerRandomFunAction()
            keepTimelineAwake(for: min(max(chosen.naturalCycleSec, 1.5), 2.6) + 0.45)
            onPokeAction?(chosen)
        })
    }

    private func consumeBurstIfNeeded(_ next: BotAvatarBurstTrigger?) {
        guard let next, !reduceMotion else { return }
        guard lastConsumedBurstId != next.id else { return }
        lastConsumedBurstId = next.id
        motion.triggerOneShot(next.action, durationSec: next.durationSec, eyeOverride: next.eyeOverride)
        keepTimelineAwake(for: next.durationSec + 0.45)
    }

    private func keepTimelineAwake(for seconds: Double) {
        isBurstTimelineActive = true
        burstSleepTask?.cancel()
        let initialNanos = UInt64(max(0.3, seconds) * 1_000_000_000)
        burstSleepTask = Task { @MainActor in
            try? await Task.sleep(nanoseconds: initialNanos)
            for _ in 0..<24 {
                guard !Task.isCancelled else { return }
                if !motion.hasActiveOneShot && (mood != .idle || resolvedDirectAction != nil || !motion.isActivelyAnimating) {
                    isBurstTimelineActive = false
                    return
                }
                try? await Task.sleep(nanoseconds: 250_000_000)
            }
            if !Task.isCancelled {
                isBurstTimelineActive = false
            }
        }
    }

    private func sampleCurrentPose(at date: Date) -> BotAvatarPose {
        motion.samplePose(at: date)
    }

    private func renderMascot(geometry: BotAvatarGeometryPair, colors: BotMascotColors, pose: BotAvatarPose) -> some View {
        let bleed = max(4.0, ceil(size * 0.14))
        return Canvas { ctx, canvasSize in
            drawMascot(ctx: &ctx, canvasSize: canvasSize, logicalSide: size, geometry: geometry, colors: colors, pose: pose)
        }
        .frame(width: size + bleed * 2, height: size + bleed * 2)
        .allowsHitTesting(false)
    }

    private func drawMascot(
        ctx: inout GraphicsContext,
        canvasSize: CGSize,
        logicalSide: CGFloat,
        geometry: BotAvatarGeometryPair,
        colors: BotMascotColors,
        pose: BotAvatarPose
    ) {
        let side = min(logicalSide, min(canvasSize.width, canvasSize.height))
        guard side > 0 else { return }
        let scale = side / 100.0
        let ox = (canvasSize.width - side) * 0.5
        let oy = (canvasSize.height - side) * 0.5

        let amp: CGFloat = compactReadabilityBoost ? 1.18 : 1.0
        let strokeBoost: CGFloat = compactReadabilityBoost ? 1.18 : 1.0

        let pivotX: CGFloat = 50.0
        let pivotY: CGFloat = 62.0
        let bodyDx = min(max(pose.bodyDx * amp, -10.0), 10.0)
        let bodyDy = min(max(pose.bodyDy * amp, -10.0), 10.0)
        let bodyRot = min(max(pose.bodyRotDeg * amp, -18.0), 18.0)
        let rad = bodyRot * .pi / 180.0
        let shear = CGAffineTransform(a: 1, b: 0, c: pose.bodySkewX, d: 1, tx: 0, ty: 0)

        let fullBodyXf = CGAffineTransform(translationX: -pivotX, y: -pivotY)
            .concatenating(CGAffineTransform(scaleX: pose.bodyScaleX, y: pose.bodyScaleY))
            .concatenating(shear)
            .concatenating(CGAffineTransform(rotationAngle: rad))
            .concatenating(CGAffineTransform(translationX: pivotX + bodyDx, y: pivotY + bodyDy))
            .concatenating(CGAffineTransform(scaleX: scale, y: scale))
            .concatenating(CGAffineTransform(translationX: ox, y: oy))

        let gradCenter = CGPoint(x: 36.0, y: 28.0).applying(fullBodyXf)
        let savedTransform = ctx.transform
        var bodyCtx = ctx
        bodyCtx.concatenate(fullBodyXf)
        bodyCtx.clip(to: geometry.bodyPath, style: FillStyle(eoFill: false))
        bodyCtx.transform = savedTransform
        bodyCtx.fill(
            Path(CGRect(origin: .zero, size: canvasSize)),
            with: .radialGradient(
                colors.bodyGradient,
                center: gradCenter,
                startRadius: 0,
                endRadius: 64.0 * scale * max(pose.bodyScaleX, pose.bodyScaleY)
            )
        )

        let eyeDx = min(max(pose.eyeDx * amp, -6.5), 6.5)
        let eyeDy = min(max(pose.eyeDy * amp, -6.5), 6.5)
        let leftCx = geometry.leftEyeCx + eyeDx
        let rightCx = geometry.rightEyeCx + eyeDx
        let baseCy = geometry.eyeCy + eyeDy
        let leftCy = baseCy + pose.leftEyeDy
        let rightCy = baseCy + pose.rightEyeDy

        switch pose.eyeStyle {
        case .normal:
            drawNormalEye(
                ctx: &ctx,
                eyePath: geometry.leftEyePath,
                originCx: geometry.leftEyeCx,
                originCy: geometry.eyeCy,
                dx: eyeDx,
                dy: eyeDy + pose.leftEyeDy,
                scaleX: pose.leftEyeScaleX,
                scaleY: pose.leftEyeScaleY,
                rotDeg: pose.leftEyeRotDeg,
                bodyXf: fullBodyXf,
                color: colors.eyes
            )
            drawNormalEye(
                ctx: &ctx,
                eyePath: geometry.rightEyePath,
                originCx: geometry.rightEyeCx,
                originCy: geometry.eyeCy,
                dx: eyeDx,
                dy: eyeDy + pose.rightEyeDy,
                scaleX: pose.rightEyeScaleX,
                scaleY: pose.rightEyeScaleY,
                rotDeg: pose.rightEyeRotDeg,
                bodyXf: fullBodyXf,
                color: colors.eyes
            )
        case .happyArc:
            drawHappyArcEye(ctx: &ctx, cx: leftCx, cy: leftCy, eyeW: geometry.eyeWidth, eyeH: geometry.eyeHeight, strokeBoost: strokeBoost, bodyXf: fullBodyXf, scale: scale, color: colors.eyes)
            drawHappyArcEye(ctx: &ctx, cx: rightCx, cy: rightCy, eyeW: geometry.eyeWidth, eyeH: geometry.eyeHeight, strokeBoost: strokeBoost, bodyXf: fullBodyXf, scale: scale, color: colors.eyes)
        case .sparkleStar:
            let r = min(max(geometry.eyeHeight * 0.46 * (compactReadabilityBoost ? 1.08 : 1.0), 5.6), 9.4)
            drawSparkleStarEye(ctx: &ctx, cx: leftCx, cy: leftCy, radius: r, bodyXf: fullBodyXf, color: colors.eyes)
            drawSparkleStarEye(ctx: &ctx, cx: rightCx, cy: rightCy, radius: r, bodyXf: fullBodyXf, color: colors.eyes)
        case .chevronSqueeze:
            drawChevronEye(ctx: &ctx, cx: leftCx, cy: leftCy, eyeW: geometry.eyeWidth, eyeH: geometry.eyeHeight, pointsRight: true, strokeBoost: strokeBoost, bodyXf: fullBodyXf, scale: scale, color: colors.eyes)
            drawChevronEye(ctx: &ctx, cx: rightCx, cy: rightCy, eyeW: geometry.eyeWidth, eyeH: geometry.eyeHeight, pointsRight: false, strokeBoost: strokeBoost, bodyXf: fullBodyXf, scale: scale, color: colors.eyes)
        case .sleepyLine:
            drawSleepyLineEye(ctx: &ctx, cx: leftCx, cy: leftCy, eyeW: geometry.eyeWidth, strokeBoost: strokeBoost, bodyXf: fullBodyXf, scale: scale, color: colors.eyes)
            drawSleepyLineEye(ctx: &ctx, cx: rightCx, cy: rightCy, eyeW: geometry.eyeWidth, strokeBoost: strokeBoost, bodyXf: fullBodyXf, scale: scale, color: colors.eyes)
        case .heartEyes:
            let s = min(max(geometry.eyeHeight * 0.48 * (compactReadabilityBoost ? 1.08 : 1.0), 5.6), 9.2)
            drawHeartEye(ctx: &ctx, cx: leftCx, cy: leftCy, size: s, bodyXf: fullBodyXf, color: colors.eyes)
            drawHeartEye(ctx: &ctx, cx: rightCx, cy: rightCy, size: s, bodyXf: fullBodyXf, color: colors.eyes)
        case .wideSurprise:
            let r = min(max(geometry.eyeWidth * 0.72 * (compactReadabilityBoost ? 1.08 : 1.0), 4.8), 7.6)
            drawWideSurpriseEye(ctx: &ctx, cx: leftCx, cy: leftCy, radius: r, bodyXf: fullBodyXf, eyeColor: colors.eyes, pupilColor: colors.base)
            drawWideSurpriseEye(ctx: &ctx, cx: rightCx, cy: rightCy, radius: r, bodyXf: fullBodyXf, eyeColor: colors.eyes, pupilColor: colors.base)
        case .skepticSlant:
            drawSkepticSlantEye(ctx: &ctx, cx: leftCx, cy: leftCy, eyeW: geometry.eyeWidth, eyeH: geometry.eyeHeight, isLeft: true, bodyXf: fullBodyXf, color: colors.eyes)
            drawSkepticSlantEye(ctx: &ctx, cx: rightCx, cy: rightCy, eyeW: geometry.eyeWidth, eyeH: geometry.eyeHeight, isLeft: false, bodyXf: fullBodyXf, color: colors.eyes)
        case .dizzyRing:
            let r = min(max(geometry.eyeWidth * 0.70 * (compactReadabilityBoost ? 1.08 : 1.0), 4.8), 7.4)
            drawDizzyRingEye(ctx: &ctx, cx: leftCx, cy: leftCy, radius: r, strokeBoost: strokeBoost, bodyXf: fullBodyXf, scale: scale, color: colors.eyes)
            drawDizzyRingEye(ctx: &ctx, cx: rightCx, cy: rightCy, radius: r, strokeBoost: strokeBoost, bodyXf: fullBodyXf, scale: scale, color: colors.eyes)
        case .gentleComfort:
            drawGentleComfortEye(ctx: &ctx, cx: leftCx, cy: leftCy, eyeW: geometry.eyeWidth, eyeH: geometry.eyeHeight, strokeBoost: strokeBoost, bodyXf: fullBodyXf, scale: scale, color: colors.eyes)
            drawGentleComfortEye(ctx: &ctx, cx: rightCx, cy: rightCy, eyeW: geometry.eyeWidth, eyeH: geometry.eyeHeight, strokeBoost: strokeBoost, bodyXf: fullBodyXf, scale: scale, color: colors.eyes)
        }
    }

    private func drawNormalEye(
        ctx: inout GraphicsContext,
        eyePath: Path,
        originCx: CGFloat,
        originCy: CGFloat,
        dx: CGFloat,
        dy: CGFloat,
        scaleX: CGFloat,
        scaleY: CGFloat,
        rotDeg: CGFloat,
        bodyXf: CGAffineTransform,
        color: Color
    ) {
        let localEye = CGAffineTransform(translationX: -originCx, y: -originCy)
            .concatenating(CGAffineTransform(scaleX: scaleX, y: scaleY))
            .concatenating(CGAffineTransform(rotationAngle: rotDeg * .pi / 180.0))
            .concatenating(CGAffineTransform(translationX: originCx + dx, y: originCy + dy))
            .concatenating(bodyXf)
        var eyeCtx = ctx
        eyeCtx.concatenate(localEye)
        eyeCtx.fill(eyePath, with: .color(color))
    }

    private func drawHappyArcEye(
        ctx: inout GraphicsContext,
        cx: CGFloat,
        cy: CGFloat,
        eyeW: CGFloat,
        eyeH: CGFloat,
        strokeBoost: CGFloat,
        bodyXf: CGAffineTransform,
        scale: CGFloat,
        color: Color
    ) {
        let rx = min(max(eyeW * 0.74, 4.8), 7.0)
        let archH = min(max(eyeH * 0.32, 4.4), 6.4)
        let lw = min(min(max(eyeW * 0.40, 2.6), 3.6) * strokeBoost, 4.4) * scale
        var p = Path()
        p.move(to: CGPoint(x: cx - rx, y: cy + archH * 0.35))
        p.addQuadCurve(to: CGPoint(x: cx + rx, y: cy + archH * 0.35), control: CGPoint(x: cx, y: cy - archH * 1.18))
        ctx.stroke(p.applying(bodyXf), with: .color(color), style: StrokeStyle(lineWidth: lw, lineCap: .round, lineJoin: .round))
    }

    private func drawSparkleStarEye(
        ctx: inout GraphicsContext,
        cx: CGFloat,
        cy: CGFloat,
        radius: CGFloat,
        bodyXf: CGAffineTransform,
        color: Color
    ) {
        let inner = radius * 0.34
        var p = Path()
        p.move(to: CGPoint(x: cx, y: cy - radius))
        p.addQuadCurve(to: CGPoint(x: cx + radius, y: cy), control: CGPoint(x: cx + inner * 0.55, y: cy - inner * 0.55))
        p.addQuadCurve(to: CGPoint(x: cx, y: cy + radius), control: CGPoint(x: cx + inner * 0.55, y: cy + inner * 0.55))
        p.addQuadCurve(to: CGPoint(x: cx - radius, y: cy), control: CGPoint(x: cx - inner * 0.55, y: cy + inner * 0.55))
        p.addQuadCurve(to: CGPoint(x: cx, y: cy - radius), control: CGPoint(x: cx - inner * 0.55, y: cy - inner * 0.55))
        p.closeSubpath()
        ctx.fill(p.applying(bodyXf), with: .color(color))
    }

    private func drawChevronEye(
        ctx: inout GraphicsContext,
        cx: CGFloat,
        cy: CGFloat,
        eyeW: CGFloat,
        eyeH: CGFloat,
        pointsRight: Bool,
        strokeBoost: CGFloat,
        bodyXf: CGAffineTransform,
        scale: CGFloat,
        color: Color
    ) {
        let dx = min(max(eyeW * 0.58, 4.0), 5.6)
        let dy = min(max(eyeH * 0.26, 3.8), 5.4)
        let dir: CGFloat = pointsRight ? 1.0 : -1.0
        let lw = min(min(max(eyeW * 0.38, 2.5), 3.5) * strokeBoost, 4.2) * scale
        var p = Path()
        p.move(to: CGPoint(x: cx - dx * dir, y: cy - dy))
        p.addLine(to: CGPoint(x: cx + dx * 0.85 * dir, y: cy))
        p.addLine(to: CGPoint(x: cx - dx * dir, y: cy + dy))
        ctx.stroke(p.applying(bodyXf), with: .color(color), style: StrokeStyle(lineWidth: lw, lineCap: .round, lineJoin: .round))
    }

    private func drawSleepyLineEye(
        ctx: inout GraphicsContext,
        cx: CGFloat,
        cy: CGFloat,
        eyeW: CGFloat,
        strokeBoost: CGFloat,
        bodyXf: CGAffineTransform,
        scale: CGFloat,
        color: Color
    ) {
        let rx = min(max(eyeW * 0.70, 4.6), 6.4)
        let lw = min(min(max(eyeW * 0.38, 2.5), 3.4) * strokeBoost, 4.2) * scale
        var p = Path()
        p.move(to: CGPoint(x: cx - rx, y: cy))
        p.addQuadCurve(to: CGPoint(x: cx + rx, y: cy), control: CGPoint(x: cx, y: cy + 2.4))
        ctx.stroke(p.applying(bodyXf), with: .color(color), style: StrokeStyle(lineWidth: lw, lineCap: .round, lineJoin: .round))
    }

    private func drawHeartEye(
        ctx: inout GraphicsContext,
        cx: CGFloat,
        cy: CGFloat,
        size s: CGFloat,
        bodyXf: CGAffineTransform,
        color: Color
    ) {
        let topY = cy - s * 0.34
        let botY = cy + s * 0.92
        var p = Path()
        p.move(to: CGPoint(x: cx, y: botY))
        p.addCurve(
            to: CGPoint(x: cx, y: topY + s * 0.10),
            control1: CGPoint(x: cx - s * 1.12, y: cy + s * 0.20),
            control2: CGPoint(x: cx - s * 1.15, y: topY - s * 0.65)
        )
        p.addCurve(
            to: CGPoint(x: cx, y: botY),
            control1: CGPoint(x: cx + s * 1.15, y: topY - s * 0.65),
            control2: CGPoint(x: cx + s * 1.12, y: cy + s * 0.20)
        )
        p.closeSubpath()
        ctx.fill(p.applying(bodyXf), with: .color(color))
    }

    private func drawWideSurpriseEye(
        ctx: inout GraphicsContext,
        cx: CGFloat,
        cy: CGFloat,
        radius r: CGFloat,
        bodyXf: CGAffineTransform,
        eyeColor: Color,
        pupilColor: Color
    ) {
        let outer = Path(ellipseIn: CGRect(x: cx - r, y: cy - r, width: r * 2, height: r * 2))
        ctx.fill(outer.applying(bodyXf), with: .color(eyeColor))
        let pr = r * 0.36
        let pcx = cx + r * 0.16
        let pcy = cy - r * 0.12
        let pupil = Path(ellipseIn: CGRect(x: pcx - pr, y: pcy - pr, width: pr * 2, height: pr * 2))
        ctx.fill(pupil.applying(bodyXf), with: .color(pupilColor))
    }

    private func drawSkepticSlantEye(
        ctx: inout GraphicsContext,
        cx: CGFloat,
        cy: CGFloat,
        eyeW: CGFloat,
        eyeH: CGFloat,
        isLeft: Bool,
        bodyXf: CGAffineTransform,
        color: Color
    ) {
        let rx = min(max(eyeW * 0.64, 4.2), 6.2)
        let ry = min(max(eyeH * 0.34, 4.2), 6.2)
        let lidSlope: CGFloat = isLeft ? 1.3 : -1.3
        var p = Path()
        p.move(to: CGPoint(x: cx - rx, y: cy - ry * 0.20 - lidSlope))
        p.addLine(to: CGPoint(x: cx + rx, y: cy - ry * 0.20 + lidSlope))
        p.addCurve(
            to: CGPoint(x: cx - rx, y: cy - ry * 0.20 - lidSlope),
            control1: CGPoint(x: cx + rx, y: cy + ry * 1.15),
            control2: CGPoint(x: cx - rx, y: cy + ry * 1.15)
        )
        p.closeSubpath()
        ctx.fill(p.applying(bodyXf), with: .color(color))
    }

    private func drawDizzyRingEye(
        ctx: inout GraphicsContext,
        cx: CGFloat,
        cy: CGFloat,
        radius r: CGFloat,
        strokeBoost: CGFloat,
        bodyXf: CGAffineTransform,
        scale: CGFloat,
        color: Color
    ) {
        let lw = min(2.2 * strokeBoost, 3.0) * scale
        let ring = Path(ellipseIn: CGRect(x: cx - r, y: cy - r, width: r * 2, height: r * 2))
        ctx.stroke(ring.applying(bodyXf), with: .color(color), style: StrokeStyle(lineWidth: lw))
        let dr = r * 0.34
        let dot = Path(ellipseIn: CGRect(x: cx - dr, y: cy - dr, width: dr * 2, height: dr * 2))
        ctx.fill(dot.applying(bodyXf), with: .color(color))
    }

    private func drawGentleComfortEye(
        ctx: inout GraphicsContext,
        cx: CGFloat,
        cy: CGFloat,
        eyeW: CGFloat,
        eyeH: CGFloat,
        strokeBoost: CGFloat,
        bodyXf: CGAffineTransform,
        scale: CGFloat,
        color: Color
    ) {
        let rx = min(max(eyeW * 0.72, 4.6), 6.8)
        let sag = min(max(eyeH * 0.28, 4.0), 5.8)
        let lw = min(min(max(eyeW * 0.38, 2.5), 3.5) * strokeBoost, 4.2) * scale
        var p = Path()
        p.move(to: CGPoint(x: cx - rx, y: cy - sag * 0.28))
        p.addQuadCurve(to: CGPoint(x: cx + rx, y: cy - sag * 0.28), control: CGPoint(x: cx, y: cy + sag * 1.05))
        ctx.stroke(p.applying(bodyXf), with: .color(color), style: StrokeStyle(lineWidth: lw, lineCap: .round, lineJoin: .round))
    }
}

private struct OptionalPokeModifier: ViewModifier {
    let enabled: Bool
    let action: () -> Void

    func body(content: Content) -> some View {
        if enabled {
            content
                .contentShape(Rectangle())
                .onTapGesture(perform: action)
        } else {
            content
        }
    }
}

/// 2×2 borderless mascot mosaic in a crisp squircle container for Bot group chats.
public struct GroupMosaicAvatarView: View {
    @Environment(\.miloPalette) private var palette
    public let members: [BotContact]
    public var size: CGFloat = 42
    public var isAnimated: Bool = false
    public var isRunning: Bool = false

    public init(members: [BotContact], size: CGFloat = 42, isAnimated: Bool = false, isRunning: Bool = false) {
        self.members = members
        self.size = size
        self.isAnimated = isAnimated
        self.isRunning = isRunning
    }

    public var body: some View {
        let shown = Array(members.prefix(4))
        let pad = max(2.5, round(size * 0.09))
        let gap = max(1.5, round(size * 0.05))
        let subSize = max(10, floor((size - pad * 2 - gap) / 2))
        let corner = round(size * 0.28)
        let topRow = Array(shown.prefix(2))
        let bottomRow = Array(shown.dropFirst(2))
        let tileMood: BotAvatarMood = isAnimated ? (isRunning ? .thinking : .aliveIdle) : .idle

        Group {
            if shown.isEmpty {
                VStack(spacing: gap) {
                    HStack(spacing: gap) {
                        placeholderTile(subSize)
                        placeholderTile(subSize)
                    }
                    HStack(spacing: gap) {
                        placeholderTile(subSize)
                        placeholderTile(subSize)
                    }
                }
            } else {
                VStack(spacing: gap) {
                    if !topRow.isEmpty {
                        HStack(spacing: gap) {
                            ForEach(topRow) { bot in
                                BotAvatarView(
                                    style: bot.avatarStyle,
                                    color: bot.avatarColor,
                                    size: subSize,
                                    mood: tileMood,
                                    phaseSeed: "grp_\(bot.id)"
                                )
                            }
                        }
                    }
                    if !bottomRow.isEmpty {
                        HStack(spacing: gap) {
                            ForEach(bottomRow) { bot in
                                BotAvatarView(
                                    style: bot.avatarStyle,
                                    color: bot.avatarColor,
                                    size: subSize,
                                    mood: tileMood,
                                    phaseSeed: "grp_\(bot.id)"
                                )
                            }
                        }
                    }
                }
            }
        }
        .frame(width: size, height: size)
        .background(palette.bgElevated, in: RoundedRectangle(cornerRadius: corner, style: .circular))
        .clipShape(RoundedRectangle(cornerRadius: corner, style: .circular))
        .overlay(
            RoundedRectangle(cornerRadius: corner, style: .circular)
                .stroke(palette.border, lineWidth: 1)
        )
    }

    private func placeholderTile(_ subSize: CGFloat) -> some View {
        RoundedRectangle(cornerRadius: round(subSize * 0.28), style: .circular)
            .fill(palette.borderStrong.opacity(0.45))
            .frame(width: subSize, height: subSize)
    }
}
