package com.nexusai.app.core

import android.graphics.Matrix
import android.graphics.Path
import com.nexusai.app.model.BotAvatarStyle
import com.nexusai.app.model.BotAvatarStyle.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

internal class BotAvatarGeometry(
    val bodyPath: Path,
    val eyesPath: Path,
    val leftEyePath: Path,
    val rightEyePath: Path,
    val leftEyeCx: Float,
    val rightEyeCx: Float,
    val eyeCy: Float,
    val eyeWidth: Float,
    val eyeHeight: Float,
)

/** Draws each animal as an outer contour and two upright capsule eyes in 100 × 100 artwork space. */
internal class BotAvatarZoo {
    companion object {
        private val geometryCache = ConcurrentHashMap<BotAvatarStyle, BotAvatarGeometry>(50)

        /** Returns cached immutable 100×100 artwork-space geometry (eliminating repeat CSG Path.op rebuilds). */
        fun geometryFor(style: BotAvatarStyle): BotAvatarGeometry =
            geometryCache.computeIfAbsent(style) { s ->
                val builder = BotAvatarZoo()
                builder.rebuildGeometry(s)
                BotAvatarGeometry(
                    bodyPath = builder.bodyPath,
                    eyesPath = builder.eyesPath,
                    leftEyePath = builder.leftEyePath,
                    rightEyePath = builder.rightEyePath,
                    leftEyeCx = builder.leftEyeCx,
                    rightEyeCx = builder.rightEyeCx,
                    eyeCy = builder.eyeCy,
                    eyeWidth = builder.eyeWidth,
                    eyeHeight = builder.eyeHeight,
                )
            }
    }

    val bodyPath = Path()
    val eyesPath = Path()
    val leftEyePath = Path()
    val rightEyePath = Path()
    var leftEyeCx = 41f
        private set
    var rightEyeCx = 59f
        private set
    var eyeCy = 54f
        private set
    var eyeWidth = 7.6f
        private set
    var eyeHeight = 17f
        private set

    private val part = Path()
    private val transform = Matrix()

    fun rebuildGeometry(style: BotAvatarStyle) {
        bodyPath.rewind()
        eyesPath.rewind()
        leftEyePath.rewind()
        rightEyePath.rewind()
        leftEyeCx = 41f
        rightEyeCx = 59f
        eyeCy = 54f
        eyeWidth = 7.6f
        eyeHeight = 17f

        when (style) {
            KITSUNE_FOX -> fox()
            MOCHI_BUNNY -> bunny()
            SHIBA_INU -> shiba()
            NEKO_CAT -> cat()
            BAMBOO_PANDA -> panda()
            RED_PANDA -> redPanda()
            RACCOON_BANDIT -> raccoon()
            TEDDY_BEAR -> bear()
            KOALA_NAP -> koala()
            CHIPMUNK_PUFF -> chipmunk()

            PENGUIN_PIP -> penguin()
            BABY_SEAL -> seal()
            SEA_OTTER -> otter()
            ORCA_WHALE -> orca()
            NARWHAL_STAR -> narwhal()
            AXOLOTL_GILL -> axolotl()
            PUFFER_ROUND -> puffer()
            OCTO_TAKOYAKI -> octopus()
            JELLY_FLOAT -> jellyfish()
            DOLPHIN_WAVE -> dolphin()

            WISE_OWL -> owl()
            DUCKLING_QUACK -> duckling()
            COCKATIEL_CREST -> cockatiel()
            SWAN_CROWN -> swan()
            TOUCAN_TROPIC -> toucan()
            KIWI_BERRY -> kiwi()
            BAT_ECHO -> bat()
            HUMMING_ZIP -> hummingbird()
            FLAMINGO_PINK -> flamingo()
            CROW_SHADOW -> crow()

            CAPYBARA_ZEN -> capybara()
            CORGI_LOAF -> corgi()
            LOP_LAMB -> lamb()
            HIGHLAND_CALF -> calf()
            PIGLET_BOOP -> piglet()
            GIRAFFE_SPOT -> giraffe()
            LION_MANE -> lion()
            ELEPHANT_TRUNK -> elephant()
            FENNEC_RADAR -> fennec()
            DEER_FAWN -> deer()

            FROG_RIBBIT -> frog()
            CHAMELEON_CURL -> chameleon()
            TURTLE_SHELL -> turtle()
            HONEY_BEE -> bee()
            LADYBUG_DOT -> ladybug()
            SNAIL_COZY -> snail()
            BABY_DINO -> dinosaur()
            TRICERA_HORN -> triceratops()
            BABY_DRAGON -> dragon()
            UNICORN_PUFF -> unicorn()
        }
    }

    // Woodland

    private fun fox() {
        merge {
            moveTo(50f, 27f)
            cubicTo(71f, 27f, 85f, 42f, 84f, 56f)
            cubicTo(83f, 71f, 70f, 77f, 59f, 86f)
            cubicTo(54f, 90f, 46f, 90f, 41f, 86f)
            cubicTo(30f, 77f, 17f, 71f, 16f, 56f)
            cubicTo(15f, 42f, 29f, 27f, 50f, 27f)
            close()
        }
        polygons(0.19f, 16, 42, 10, 9, 26, 14, 44, 33, 36, 50)
        polygons(0.18f, 29, 50, 7, 59, 24, 68, 38, 61)
        eyes(55, height = 17.5f)
    }

    private fun bunny() {
        superellipse(50, 63, 39, 28, 2.5)
        capsules(33, 31, 17, 46, -12f)
        eyes(62, height = 18.5f)
    }

    private fun shiba() {
        superellipse(50, 57, 38, 33, 3.2)
        polygons(0.25f, 15, 39, 19, 11, 27, 15, 43, 31, 36, 47)
        eyes(54)
    }

    private fun cat() {
        superellipse(50, 57, 37, 32, 3.4)
        polygons(0.18f, 15, 39, 14, 10, 42, 30, 36, 47)
        capsules(16, 60, 15, 8, 13f)
        capsules(17, 69, 13, 7, -9f)
        eyes(56, width = 7.2f, height = 18.5f)
    }

    private fun panda() {
        merge {
            moveTo(50f, 24f)
            cubicTo(72f, 24f, 85f, 40f, 89f, 60f)
            cubicTo(94f, 80f, 76f, 91f, 50f, 91f)
            cubicTo(24f, 91f, 6f, 80f, 11f, 60f)
            cubicTo(15f, 40f, 28f, 24f, 50f, 24f)
            close()
        }
        ovals(23, 27, 14, 14)
        capsule(53, 22, 10, 21, 47f)
        eyes(56, width = 8.2f)
    }

    private fun redPanda() {
        superellipse(50, 58, 35, 31, 2.5)
        polygons(0.31f, 17, 44, 8, 16, 23, 10, 42, 31, 37, 48)
        capsules(21, 56, 27, 15, -26f)
        capsules(22, 65, 24, 13, -27f)
        eyes(54, height = 16.5f)
    }

    private fun raccoon() {
        superellipse(50, 58, 35, 31, 2.7)
        polygons(0.32f, 17, 42, 14, 14, 24, 11, 44, 33, 36, 48)
        polygons(0.23f, 34, 41, 9, 54, 18, 59, 7, 65, 17, 71, 27, 73, 39, 63)
        eyes(55, spacing = 19f)
    }

    private fun bear() {
        superellipse(50, 56, 37, 34, 2.55)
        ovals(23, 24, 14, 14)
        eyes(53, width = 8.2f, height = 15.5f)
    }

    private fun koala() {
        oval(50, 56, 31, 32)
        polarBlob(24, 44, 17f, 7, 1.2f, 10f, paired = true)
        eyes(54, spacing = 16f, height = 16f)
    }

    private fun chipmunk() {
        oval(50, 49, 30, 32)
        ovals(28, 23, 10, 11)
        ovals(33, 65, 24, 24)
        eyes(53, spacing = 16.5f, height = 15.5f)
    }

    // Ocean

    private fun penguin() {
        merge {
            moveTo(50f, 8f)
            cubicTo(73f, 8f, 84f, 36f, 84f, 62f)
            cubicTo(84f, 82f, 73f, 92f, 50f, 92f)
            cubicTo(27f, 92f, 16f, 82f, 16f, 62f)
            cubicTo(16f, 36f, 27f, 8f, 50f, 8f)
            close()
        }
        capsules(19, 63, 13, 28, 29f)
        eyes(47)
    }

    private fun seal() {
        superellipse(50, 54, 39, 30, 2.5)
        capsules(23, 75, 27, 14, -24f)
        eyes(52, spacing = 18.5f, height = 18f)
    }

    private fun otter() {
        superellipse(50, 50, 32, 31, 3.5)
        ovals(19, 49, 9, 10)
        ovals(37, 70, 23, 16)
        eyes(50, height = 16.5f)
    }

    private fun orca() {
        superellipse(50, 58, 35, 30, 2.45)
        merge {
            moveTo(36f, 35f)
            cubicTo(39f, 21f, 53f, 8f, 60f, 8f)
            cubicTo(65f, 8f, 58f, 19f, 60f, 28f)
            cubicTo(61f, 34f, 64f, 38f, 66f, 41f)
            close()
        }
        sweptFlippers()
        eyes(54, height = 17.5f)
    }

    private fun narwhal() {
        oval(50, 57, 36, 32)
        sweptFlippers()
        merge {
            moveTo(40f, 38f)
            cubicTo(42f, 28f, 46f, 15f, 48f, 11f)
            cubicTo(49f, 8f, 51f, 8f, 52f, 11f)
            cubicTo(54f, 15f, 58f, 28f, 60f, 38f)
            close()
        }
        eyes(54, spacing = 18.5f)
    }

    private fun axolotl() {
        superellipse(50, 56, 32, 31, 3.15)
        capsules(22, 35, 32, 11, 39f)
        capsules(21, 51, 31, 11, 7f)
        capsules(21, 67, 29, 11, -23f)
        eyes(54, spacing = 17f)
    }

    private fun puffer() {
        polarBlob(50, 50, 36f, 12, 4.2f, -90f)
        capsules(16, 62, 18, 11, -25f)
        eyes(49, spacing = 18f, height = 16f)
    }

    private fun octopus() {
        merge {
            moveTo(50f, 9f)
            cubicTo(73f, 9f, 86f, 31f, 86f, 56f)
            cubicTo(86f, 73f, 77f, 82f, 50f, 82f)
            cubicTo(23f, 82f, 14f, 73f, 14f, 56f)
            cubicTo(14f, 31f, 27f, 9f, 50f, 9f)
            close()
        }
        ovals(22, 75, 13, 12)
        ovals(41, 78, 11, 14)
        eyes(50, height = 18f)
    }

    private fun jellyfish() {
        dome(9f, 68f, 9f)
        capsules(28, 70, 11, 35)
        capsule(50, 74, 12, 36)
        eyes(43, spacing = 17.5f, height = 17f)
    }

    private fun dolphin() {
        superellipse(50, 57, 34, 28, 2.7)
        merge {
            moveTo(33f, 37f)
            cubicTo(37f, 24f, 43f, 14f, 60f, 13f)
            cubicTo(68f, 12f, 73f, 15f, 69f, 18f)
            cubicTo(59f, 22f, 59f, 28f, 63f, 36f)
            close()
        }
        capsules(20, 60, 25, 13, -24f)
        eyes(55, width = 7.2f, height = 16.5f)
    }

    // Sky

    private fun owl() {
        superellipse(50, 55, 37, 35, 2.35)
        mergePair {
            moveTo(18f, 45f)
            cubicTo(13f, 37f, 11f, 23f, 14f, 14f)
            cubicTo(15f, 11f, 17f, 11f, 19f, 14f)
            cubicTo(25f, 22f, 30f, 21f, 43f, 27f)
            cubicTo(36f, 36f, 25f, 42f, 18f, 45f)
            close()
        }
        capsules(20, 65, 17, 27, -17f)
        eyes(50, spacing = 18.5f, height = 18.5f)
    }

    private fun duckling() {
        superellipse(50, 56, 34, 31, 2.45)
        merge {
            moveTo(41f, 32f)
            cubicTo(34f, 25f, 35f, 14f, 43f, 12f)
            cubicTo(46f, 11f, 49f, 13f, 47f, 16f)
            cubicTo(45f, 19f, 47f, 23f, 51f, 24f)
            cubicTo(51f, 16f, 58f, 13f, 63f, 16f)
            cubicTo(67f, 18f, 66f, 21f, 63f, 22f)
            cubicTo(59f, 24f, 60f, 28f, 61f, 33f)
            close()
        }
        capsules(20, 65, 24, 13, 28f)
        eyes(53, width = 8f)
    }

    private fun cockatiel() {
        oval(50, 56, 33, 33)
        merge {
            moveTo(39f, 33f)
            cubicTo(38f, 20f, 42f, 10f, 53f, 8f)
            cubicTo(59f, 7f, 65f, 11f, 62f, 14f)
            cubicTo(53f, 15f, 52f, 22f, 57f, 31f)
            close()
        }
        capsules(20, 59, 24, 14, -30f)
        capsules(25, 67, 21, 13, -25f)
        eyes(51, spacing = 17.5f, height = 18f)
    }

    private fun swan() {
        superellipse(50, 55, 32, 33, 2.3)
        polygon(0.22f, 31, 34, 30, 17, 41, 23, 50, 10, 59, 23, 70, 17, 69, 34)
        capsules(20, 57, 24, 12, 39f)
        capsules(23, 66, 23, 12, 35f)
        capsules(28, 73, 19, 12, 37f)
        eyes(51, width = 7.2f, height = 18f)
    }

    private fun toucan() {
        superellipse(50, 57, 33, 31, 2.6)
        merge {
            moveTo(34f, 34f)
            cubicTo(41f, 16f, 60f, 9f, 76f, 12f)
            cubicTo(82f, 13f, 83f, 16f, 78f, 18f)
            cubicTo(65f, 22f, 65f, 31f, 64f, 36f)
            close()
        }
        mergePair {
            moveTo(26f, 63f)
            cubicTo(18f, 60f, 10f, 56f, 9f, 60f)
            cubicTo(9f, 67f, 23f, 77f, 35f, 78f)
            close()
        }
        eyes(52, width = 7.2f, spacing = 18.5f)
    }

    private fun kiwi() {
        merge {
            moveTo(50f, 25f)
            cubicTo(69f, 25f, 84f, 48f, 87f, 65f)
            cubicTo(91f, 82f, 76f, 91f, 50f, 91f)
            cubicTo(24f, 91f, 9f, 82f, 13f, 65f)
            cubicTo(16f, 48f, 31f, 25f, 50f, 25f)
            close()
        }
        merge {
            moveTo(46f, 31f)
            cubicTo(46f, 22f, 40f, 18f, 32f, 17f)
            cubicTo(27f, 16f, 29f, 12f, 34f, 12f)
            cubicTo(45f, 11f, 54f, 20f, 54f, 31f)
            close()
        }
        eyes(56, spacing = 16f, height = 15.5f)
    }

    private fun bat() {
        superellipse(50, 57, 27, 29, 2.7)
        polygons(0.20f, 23, 43, 20, 10, 31, 16, 44, 34, 37, 46)
        batWings()
        eyes(55, spacing = 16.5f, height = 16.5f)
    }

    private fun hummingbird() {
        oval(50, 53, 27, 31)
        mergePair {
            moveTo(30f, 62f)
            cubicTo(15f, 51f, 10f, 34f, 8f, 22f)
            cubicTo(7f, 17f, 11f, 17f, 15f, 20f)
            cubicTo(32f, 29f, 42f, 42f, 47f, 56f)
            close()
        }
        polygon(0.28f, 34, 75, 66, 75, 66, 88, 55, 86, 50, 92, 45, 86, 34, 88)
        eyes(48, width = 7.2f, height = 17.5f)
    }

    private fun flamingo() {
        oval(50, 55, 31, 32)
        merge {
            moveTo(43f, 35f)
            cubicTo(45f, 27f, 35f, 24f, 39f, 15f)
            cubicTo(42f, 7f, 53f, 7f, 62f, 10f)
            cubicTo(66f, 12f, 64f, 15f, 60f, 15f)
            cubicTo(52f, 14f, 47f, 17f, 51f, 22f)
            cubicTo(56f, 27f, 59f, 29f, 57f, 36f)
            close()
        }
        mergePair {
            moveTo(31f, 52f)
            cubicTo(23f, 56f, 15f, 55f, 11f, 51f)
            cubicTo(7f, 50f, 9f, 59f, 16f, 63f)
            cubicTo(8f, 61f, 13f, 70f, 23f, 73f)
            cubicTo(27f, 75f, 32f, 76f, 36f, 74f)
            close()
        }
        eyes(50, width = 7.2f, height = 18.5f)
    }

    private fun crow() {
        superellipse(50, 55, 32, 34, 2.6)
        polygon(0.25f, 27, 35, 31, 15, 42, 20, 47, 8, 56, 19, 69, 13, 69, 36)
        mergePair {
            moveTo(35f, 52f)
            cubicTo(24f, 61f, 18f, 71f, 10f, 76f)
            cubicTo(5f, 82f, 27f, 88f, 44f, 84f)
            close()
        }
        eyes(51, spacing = 19f, height = 18.5f)
    }

    // Savanna

    private fun capybara() {
        superellipse(50, 57, 39, 29, 4.5)
        ovals(23, 32, 10, 11)
        oval(50, 22, 13, 13)
        eyes(56, height = 15.5f)
    }

    private fun corgi() {
        superellipse(50, 62, 40, 27, 3.1)
        mergePair {
            moveTo(17f, 54f)
            cubicTo(9f, 43f, 9f, 19f, 15f, 11f)
            cubicTo(19f, 5f, 27f, 14f, 32f, 20f)
            cubicTo(40f, 29f, 44f, 40f, 46f, 48f)
            close()
        }
        eyes(60, spacing = 19f, height = 17.5f)
    }

    private fun lamb() {
        superellipse(50, 57, 32, 32, 2.5)
        polarBlob(50, 44, 30f, 9, 5.5f, -90f)
        capsules(19, 52, 24, 14, -28f)
        eyes(54, spacing = 17f, height = 16f)
    }

    private fun calf() {
        superellipse(50, 59, 33, 31, 3.1)
        mergePair {
            moveTo(36f, 46f)
            cubicTo(15f, 45f, 11f, 26f, 18f, 13f)
            cubicTo(20f, 9f, 23f, 10f, 23f, 14f)
            cubicTo(23f, 26f, 27f, 30f, 40f, 31f)
            close()
        }
        capsules(19, 51, 22, 12, 17f)
        eyes(55, width = 8f)
    }

    private fun piglet() {
        superellipse(50, 55, 38, 34, 2.25)
        mergePair {
            moveTo(20f, 48f)
            cubicTo(12f, 41f, 7f, 19f, 12f, 16f)
            cubicTo(19f, 10f, 37f, 18f, 43f, 28f)
            cubicTo(46f, 32f, 41f, 36f, 35f, 35f)
            cubicTo(29f, 34f, 27f, 47f, 20f, 48f)
            close()
        }
        eyes(55, spacing = 16f, width = 8f, height = 15f)
    }

    private fun giraffe() {
        superellipse(50, 60, 33, 30, 2.65)
        capsules(37, 29, 10, 30, -6f)
        ovals(36, 16, 8, 8)
        capsules(20, 43, 25, 13, 27f)
        eyes(58, spacing = 16f)
    }

    private fun lion() {
        polarBlob(50, 50, 36.5f, 10, 5.5f, -90f)
        eyes(50, spacing = 19.5f, height = 18.5f)
    }

    private fun elephant() {
        superellipse(50, 51, 30, 33, 2.5)
        mergePair {
            moveTo(35f, 31f)
            cubicTo(24f, 20f, 9f, 23f, 8f, 39f)
            cubicTo(7f, 46f, 13f, 47f, 11f, 51f)
            cubicTo(8f, 55f, 10f, 63f, 15f, 64f)
            cubicTo(15f, 77f, 30f, 81f, 39f, 68f)
            close()
        }
        capsule(50, 80, 15, 24)
        eyes(48, spacing = 18f, height = 17f)
    }

    private fun fennec() {
        merge {
            moveTo(50f, 38f)
            cubicTo(75f, 38f, 80f, 56f, 74f, 73f)
            cubicTo(70f, 83f, 58f, 89f, 50f, 89f)
            cubicTo(42f, 89f, 30f, 83f, 26f, 73f)
            cubicTo(20f, 56f, 25f, 38f, 50f, 38f)
            close()
        }
        mergePair {
            moveTo(28f, 63f)
            cubicTo(10f, 49f, 6f, 24f, 11f, 12f)
            cubicTo(13f, 6f, 16f, 7f, 22f, 11f)
            cubicTo(41f, 23f, 50f, 40f, 45f, 55f)
            close()
        }
        eyes(61, spacing = 15.5f, width = 7f, height = 17f)
    }

    private fun deer() {
        oval(50, 61, 33, 29)
        capsules(22, 46, 27, 13, 17f)
        capsules(34, 29, 8, 39, -14f)
        capsules(27, 23, 8, 24, -36f)
        capsules(37, 21, 8, 24, 18f)
        eyes(58, spacing = 16.5f, height = 16.5f)
    }

    // Critters

    private fun frog() {
        superellipse(50, 59, 41, 30, 2.65)
        ovals(31, 31, 17, 17)
        eyes(50, spacing = 19.5f, width = 8.2f, height = 15f)
    }

    private fun chameleon() {
        superellipse(46, 56, 34, 29, 2.5)
        merge {
            moveTo(28f, 37f)
            cubicTo(32f, 22f, 41f, 14f, 53f, 9f)
            cubicTo(57f, 8f, 59f, 10f, 58f, 15f)
            cubicTo(57f, 25f, 63f, 31f, 68f, 38f)
            close()
        }
        merge {
            moveTo(62f, 62f)
            cubicTo(66f, 52f, 84f, 49f, 90f, 64f)
            cubicTo(98f, 83f, 80f, 96f, 65f, 90f)
            cubicTo(60f, 88f, 53f, 84f, 50f, 81f)
            close()
        }
        subtract {
            moveTo(79f, 61f)
            cubicTo(86f, 61f, 88f, 71f, 83f, 77f)
            cubicTo(80f, 80f, 74f, 81f, 72f, 77f)
            cubicTo(70f, 73f, 74f, 68f, 78f, 70f)
            cubicTo(81f, 71f, 82f, 67f, 78f, 66f)
            cubicTo(75f, 65f, 76f, 61f, 79f, 61f)
            close()
        }
        eyes(52, centerX = 46f, spacing = 17f, height = 16f)
    }

    private fun turtle() {
        dome(11f, 63f, 8f)
        superellipse(50, 61, 32, 29, 2.8)
        capsules(22, 74, 24, 13, -24f)
        eyes(55, width = 8f, height = 16.5f)
    }

    private fun bee() {
        oval(50, 57, 33, 33)
        mergePair {
            moveTo(31f, 34f)
            cubicTo(29f, 29f, 31f, 21f, 26f, 17f)
            quadTo(22f, 13f, 26f, 11f)
            cubicTo(36f, 10f, 40f, 24f, 39f, 34f)
            close()
        }
        ovals(24, 15, 7, 7)
        capsules(19, 55, 19, 27, -40f)
        eyes(53, spacing = 16.5f)
    }

    private fun ladybug() {
        dome(23f, 91f, 10f)
        capsules(34, 24, 8, 22, -29f)
        ovals(29, 15, 6, 6)
        subtract {
            addRoundedPolygon(this, 0.34f, intArrayOf(44, 94, 48, 81, 52, 81, 56, 94))
        }
        eyes(53, spacing = 17.5f, height = 16.5f)
    }

    private fun snail() {
        superellipse(44, 61, 35, 26, 2.6)
        oval(70, 62, 22, 24)
        capsule(29, 33, 10, 35)
        capsule(58, 30, 10, 38)
        oval(29, 18, 9, 9)
        oval(58, 14, 8, 8)
        eyes(56, centerX = 45f, spacing = 16.5f, height = 16f)
    }

    private fun dinosaur() {
        superellipse(50, 57, 38, 32, 2.7)
        capsule(50, 23, 17, 30)
        capsules(30, 26, 14, 27, -24f)
        capsules(18, 38, 12, 23, -45f)
        eyes(55, height = 17.5f)
    }

    private fun triceratops() {
        polarBlob(50, 53, 38f, 7, 4.5f, -90f)
        polygons(0.32f, 23, 43, 19, 11, 26, 11, 40, 37)
        polygon(0.40f, 41, 28, 47, 8, 53, 8, 59, 28)
        eyes(53, spacing = 18.5f, width = 8f, height = 17f)
    }

    private fun dragon() {
        superellipse(50, 57, 30, 33, 3.3)
        mergePair {
            moveTo(23f, 42f)
            cubicTo(15f, 33f, 18f, 18f, 27f, 11f)
            cubicTo(32f, 7f, 36f, 10f, 33f, 15f)
            cubicTo(29f, 24f, 35f, 29f, 41f, 33f)
            close()
        }
        mergePair {
            moveTo(30f, 48f)
            cubicTo(22f, 46f, 15f, 38f, 11f, 36f)
            cubicTo(7f, 34f, 7f, 47f, 11f, 57f)
            cubicTo(14f, 55f, 18f, 59f, 18f, 64f)
            cubicTo(22f, 61f, 26f, 64f, 26f, 70f)
            lineTo(35f, 64f)
            close()
        }
        eyes(54, spacing = 17.5f)
    }

    private fun unicorn() {
        superellipse(50, 59, 38, 31, 2.45)
        polygons(0.30f, 16, 43, 17, 21, 23, 18, 42, 34)
        merge {
            moveTo(38f, 37f)
            cubicTo(41f, 28f, 44f, 17f, 47f, 11f)
            cubicTo(49f, 7f, 51f, 7f, 53f, 11f)
            cubicTo(56f, 17f, 59f, 28f, 62f, 37f)
            close()
        }
        eyes(56, spacing = 18f, height = 18f)
    }

    private fun sweptFlippers() = mergePair {
        moveTo(25f, 54f)
        cubicTo(21f, 61f, 13f, 67f, 9f, 70f)
        cubicTo(4f, 74f, 12f, 77f, 20f, 76f)
        cubicTo(28f, 75f, 33f, 69f, 35f, 63f)
        close()
    }

    private fun batWings() = mergePair {
        moveTo(31f, 50f)
        cubicTo(22f, 50f, 15f, 42f, 11f, 34f)
        cubicTo(10f, 31f, 7f, 33f, 7f, 38f)
        cubicTo(6f, 48f, 8f, 61f, 11f, 70f)
        cubicTo(16f, 61f, 21f, 64f, 24f, 74f)
        cubicTo(28f, 67f, 32f, 70f, 37f, 73f)
        close()
    }

    private fun dome(top: Float, bottom: Float, left: Float) = merge {
        val mid = top + (bottom - top) * 0.78f
        moveTo(50f, top)
        cubicTo(76f, top, 100f - left, mid, 100f - left, bottom - 11f)
        cubicTo(100f - left, bottom, 76f, bottom, 50f, bottom)
        cubicTo(24f, bottom, left, bottom, left, bottom - 11f)
        cubicTo(left, mid, 24f, top, 50f, top)
        close()
    }

    private fun oval(cx: Int, cy: Int, rx: Int, ry: Int) = merge {
        addOval((cx - rx).toFloat(), (cy - ry).toFloat(), (cx + rx).toFloat(), (cy + ry).toFloat(), Path.Direction.CW)
    }

    private fun ovals(cx: Int, cy: Int, rx: Int, ry: Int) = mergePair {
        addOval((cx - rx).toFloat(), (cy - ry).toFloat(), (cx + rx).toFloat(), (cy + ry).toFloat(), Path.Direction.CW)
    }

    private fun capsule(cx: Int, cy: Int, width: Int, height: Int, angle: Float = 0f) = merge {
        addCapsule(this, cx.toFloat(), cy.toFloat(), width.toFloat(), height.toFloat())
        if (angle != 0f) {
            transform.setRotate(angle, cx.toFloat(), cy.toFloat())
            transform(transform)
        }
    }

    private fun capsules(cx: Int, cy: Int, width: Int, height: Int, angle: Float = 0f) = mergePair {
        addCapsule(this, cx.toFloat(), cy.toFloat(), width.toFloat(), height.toFloat())
        if (angle != 0f) {
            transform.setRotate(angle, cx.toFloat(), cy.toFloat())
            transform(transform)
        }
    }

    private fun eyes(
        cy: Int,
        spacing: Float = 18f,
        width: Float = 7.6f,
        height: Float = 17f,
        centerX: Float = 50f,
    ) {
        val offset = spacing * 0.5f
        leftEyeCx = centerX - offset
        rightEyeCx = centerX + offset
        eyeCy = cy.toFloat()
        eyeWidth = width
        eyeHeight = height
        addCapsule(leftEyePath, leftEyeCx, eyeCy, width, height)
        addCapsule(rightEyePath, rightEyeCx, eyeCy, width, height)
        addCapsuleEyes(eyesPath, centerX, eyeCy, spacing, width, height)
    }

    private fun addCapsuleEyes(path: Path, cx: Float, cy: Float, spacing: Float, eyeW: Float, eyeH: Float) {
        val offset = spacing * 0.5f
        addCapsule(path, cx - offset, cy, eyeW, eyeH)
        addCapsule(path, cx + offset, cy, eyeW, eyeH)
    }

    private fun addCapsule(path: Path, cx: Float, cy: Float, width: Float, height: Float) {
        val halfWidth = width * 0.5f
        val halfHeight = height * 0.5f
        val radius = minOf(halfWidth, halfHeight)
        path.addRoundRect(
            cx - halfWidth, cy - halfHeight, cx + halfWidth, cy + halfHeight,
            radius, radius, Path.Direction.CW,
        )
    }

    private fun polygon(rounding: Float, vararg points: Int) = merge {
        addRoundedPolygon(this, rounding, points)
    }

    private fun polygons(rounding: Float, vararg points: Int) = mergePair {
        addRoundedPolygon(this, rounding, points)
    }

    private fun addRoundedPolygon(path: Path, rounding: Float, points: IntArray) {
        val size = points.size
        for (index in points.indices step 2) {
            val previous = (index + size - 2) % size
            val next = (index + 2) % size
            val x = points[index].toFloat()
            val y = points[index + 1].toFloat()
            val startX = x + (points[previous] - x) * rounding
            val startY = y + (points[previous + 1] - y) * rounding
            val endX = x + (points[next] - x) * rounding
            val endY = y + (points[next + 1] - y) * rounding
            if (index == 0) path.moveTo(startX, startY) else path.lineTo(startX, startY)
            path.quadTo(x, y, endX, endY)
        }
        path.close()
    }

    private fun superellipse(cx: Int, cy: Int, rx: Int, ry: Int, exponent: Double) = merge {
        addSuperellipse(this, cx, cy, rx, ry, exponent)
    }

    private fun addSuperellipse(path: Path, cx: Int, cy: Int, rx: Int, ry: Int, exponent: Double) {
        val power = 2.0 / exponent
        addSmoothClosedCurve(path, 48) { theta, points, index ->
            val x = cos(theta)
            val y = sin(theta)
            points[index] = (cx + rx * sign(x) * abs(x).pow(power)).toFloat()
            points[index + 1] = (cy + ry * sign(y) * abs(y).pow(power)).toFloat()
        }
    }

    private fun polarBlob(
        cx: Int, cy: Int, radius: Float, lobes: Int, depth: Float, phaseDegrees: Float,
        paired: Boolean = false,
    ) {
        part.rewind()
        addPeriodicPolarBlob(part, cx, cy, radius, lobes, depth, phaseDegrees)
        joinPart(paired)
    }

    private fun addPeriodicPolarBlob(
        path: Path, cx: Int, cy: Int, radius: Float, lobes: Int, depth: Float, phaseDegrees: Float,
    ) {
        val phase = phaseDegrees * PI / 180.0
        addSmoothClosedCurve(path, lobes * 8) { theta, points, index ->
            val angle = theta + phase
            val distance = radius + depth * cos(theta * lobes)
            points[index] = (cx + distance * cos(angle)).toFloat()
            points[index + 1] = (cy + distance * sin(angle)).toFloat()
        }
    }

    /** Interpolates the sampled perimeter with closed Catmull–Rom cubics. */
    private inline fun addSmoothClosedCurve(
        path: Path,
        count: Int,
        sample: (theta: Double, points: FloatArray, index: Int) -> Unit,
    ) {
        val points = FloatArray(count * 2)
        val step = 2.0 * PI / count
        for (i in 0 until count) sample(i * step, points, i * 2)
        path.moveTo(points[0], points[1])
        for (i in 0 until count) {
            val previous = (i + count - 1) % count * 2
            val current = i * 2
            val next = (i + 1) % count * 2
            val following = (i + 2) % count * 2
            path.cubicTo(
                points[current] + (points[next] - points[previous]) / 6f,
                points[current + 1] + (points[next + 1] - points[previous + 1]) / 6f,
                points[next] - (points[following] - points[current]) / 6f,
                points[next + 1] - (points[following + 1] - points[current + 1]) / 6f,
                points[next], points[next + 1],
            )
        }
        path.close()
    }

    private inline fun merge(drawPart: Path.() -> Unit) {
        part.rewind()
        part.drawPart()
        joinPart(paired = false)
    }

    private inline fun mergePair(drawLeft: Path.() -> Unit) {
        part.rewind()
        part.drawLeft()
        joinPart(paired = true)
    }

    private fun joinPart(paired: Boolean) {
        bodyPath.op(part, Path.Op.UNION)
        if (paired) {
            transform.setScale(-1f, 1f, 50f, 0f)
            part.transform(transform)
            bodyPath.op(part, Path.Op.UNION)
        }
    }

    private inline fun subtract(drawCutout: Path.() -> Unit) {
        part.rewind()
        part.drawCutout()
        bodyPath.op(part, Path.Op.DIFFERENCE)
    }
}
