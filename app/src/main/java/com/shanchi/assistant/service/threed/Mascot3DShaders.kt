package com.shanchi.assistant.service.threed

import android.opengl.GLES20

/**
 * Compiles and holds OpenGL ES 2.0 shader programs for 3D mascots,
 * soft ground shadows/ripples, and the 3D iridescent Siri orb.
 */
internal class Mascot3DShaders {

    val plushProgram: Int
    val plushPosLoc: Int
    val plushNormLoc: Int
    val plushMvpLoc: Int
    val plushModelLoc: Int
    val plushNormalMatLoc: Int
    val plushBaseColorLoc: Int
    val plushRimColorLoc: Int
    val plushEmissiveLoc: Int
    val plushSpecLoc: Int
    val plushShininessLoc: Int
    val plushFresnelLoc: Int
    val plushFurLoc: Int
    val plushContourLoc: Int

    val discProgram: Int
    val discPosLoc: Int
    val discMvpLoc: Int
    val discColorLoc: Int
    val discRingModeLoc: Int
    val discTimeLoc: Int

    val orbProgram: Int
    val orbPosLoc: Int
    val orbNormLoc: Int
    val orbMvpLoc: Int
    val orbModelLoc: Int
    val orbTimeLoc: Int
    val orbAccentLoc: Int
    val orbEnergyLoc: Int

    init {
        plushProgram = linkProgram(PLUSH_VERTEX_SHADER, PLUSH_FRAGMENT_SHADER)
        plushPosLoc = GLES20.glGetAttribLocation(plushProgram, "aPosition")
        plushNormLoc = GLES20.glGetAttribLocation(plushProgram, "aNormal")
        plushMvpLoc = GLES20.glGetUniformLocation(plushProgram, "uMvpMatrix")
        plushModelLoc = GLES20.glGetUniformLocation(plushProgram, "uModelMatrix")
        plushNormalMatLoc = GLES20.glGetUniformLocation(plushProgram, "uNormalMatrix")
        plushBaseColorLoc = GLES20.glGetUniformLocation(plushProgram, "uBaseColor")
        plushRimColorLoc = GLES20.glGetUniformLocation(plushProgram, "uRimColor")
        plushEmissiveLoc = GLES20.glGetUniformLocation(plushProgram, "uEmissive")
        plushSpecLoc = GLES20.glGetUniformLocation(plushProgram, "uSpecular")
        plushShininessLoc = GLES20.glGetUniformLocation(plushProgram, "uShininess")
        plushFresnelLoc = GLES20.glGetUniformLocation(plushProgram, "uFresnel")
        plushFurLoc = GLES20.glGetUniformLocation(plushProgram, "uFurStrength")
        plushContourLoc = GLES20.glGetUniformLocation(plushProgram, "uContourStrength")

        discProgram = linkProgram(DISC_VERTEX_SHADER, DISC_FRAGMENT_SHADER)
        discPosLoc = GLES20.glGetAttribLocation(discProgram, "aPosition")
        discMvpLoc = GLES20.glGetUniformLocation(discProgram, "uMvpMatrix")
        discColorLoc = GLES20.glGetUniformLocation(discProgram, "uColor")
        discRingModeLoc = GLES20.glGetUniformLocation(discProgram, "uRingMode")
        discTimeLoc = GLES20.glGetUniformLocation(discProgram, "uTime")

        orbProgram = linkProgram(ORB_VERTEX_SHADER, ORB_FRAGMENT_SHADER)
        orbPosLoc = GLES20.glGetAttribLocation(orbProgram, "aPosition")
        orbNormLoc = GLES20.glGetAttribLocation(orbProgram, "aNormal")
        orbMvpLoc = GLES20.glGetUniformLocation(orbProgram, "uMvpMatrix")
        orbModelLoc = GLES20.glGetUniformLocation(orbProgram, "uModelMatrix")
        orbTimeLoc = GLES20.glGetUniformLocation(orbProgram, "uTime")
        orbAccentLoc = GLES20.glGetUniformLocation(orbProgram, "uAccent")
        orbEnergyLoc = GLES20.glGetUniformLocation(orbProgram, "uEnergy")
    }

    fun release() {
        GLES20.glDeleteProgram(plushProgram)
        GLES20.glDeleteProgram(discProgram)
        GLES20.glDeleteProgram(orbProgram)
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            error("Shader compilation failed: $log")
        }
        return shader
    }

    private fun linkProgram(vertSrc: String, fragSrc: String): Int {
        val vert = compileShader(GLES20.GL_VERTEX_SHADER, vertSrc)
        val frag = compileShader(GLES20.GL_FRAGMENT_SHADER, fragSrc)
        val program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, vert)
        GLES20.glAttachShader(program, frag)
        GLES20.glLinkProgram(program)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        GLES20.glDeleteShader(vert)
        GLES20.glDeleteShader(frag)
        if (linked[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(program)
            GLES20.glDeleteProgram(program)
            error("Program link failed: $log")
        }
        return program
    }

    companion object {
        private const val PLUSH_VERTEX_SHADER = """
            uniform mat4 uMvpMatrix;
            uniform mat4 uModelMatrix;
            uniform mat3 uNormalMatrix;
            attribute vec3 aPosition;
            attribute vec3 aNormal;
            varying vec3 vWorldNormal;
            varying vec3 vWorldPos;
            varying vec3 vLocalPos;
            void main() {
                vec4 worldPos = uModelMatrix * vec4(aPosition, 1.0);
                vWorldPos = worldPos.xyz;
                vWorldNormal = normalize(uNormalMatrix * aNormal);
                vLocalPos = aPosition;
                gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
            }
        """

        private const val ORB_VERTEX_SHADER = """
            uniform mat4 uMvpMatrix;
            uniform mat4 uModelMatrix;
            attribute vec3 aPosition;
            attribute vec3 aNormal;
            varying vec3 vWorldNormal;
            varying vec3 vWorldPos;
            void main() {
                vec4 worldPos = uModelMatrix * vec4(aPosition, 1.0);
                vWorldPos = worldPos.xyz;
                vWorldNormal = normalize(mat3(uModelMatrix) * aNormal);
                gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
            }
        """

        private const val PLUSH_FRAGMENT_SHADER = """
            precision mediump float;
            uniform vec4 uBaseColor;
            uniform vec3 uRimColor;
            uniform vec3 uEmissive;
            uniform float uSpecular;
            uniform float uShininess;
            uniform float uFresnel;
            uniform float uFurStrength;
            uniform float uContourStrength;
            varying vec3 vWorldNormal;
            varying vec3 vWorldPos;
            varying vec3 vLocalPos;

            void main() {
                vec3 N = normalize(vWorldNormal);
                vec3 V = normalize(vec3(0.0, 0.28, 2.84) - vWorldPos);

                vec3 keyDir = normalize(vec3(0.42, 0.82, 0.72));
                vec3 fillDir = normalize(vec3(-0.68, 0.28, 0.54));

                float keyDiff = max(dot(N, keyDir), 0.0);
                float fillDiff = max(dot(N, fillDir), 0.0);

                // Wrap diffuse keeps plush shapes bright and soft without blowing out light pastels
                float softKey = clamp((dot(N, keyDir) + 0.52) / 1.52, 0.0, 1.0);
                float hemi = N.y * 0.5 + 0.5;
                vec3 shadowTint = mix(vec3(0.76, 0.73, 0.84), vec3(1.00, 0.99, 0.96), softKey);
                vec3 ambient = mix(vec3(0.56, 0.54, 0.64), vec3(0.88, 0.87, 0.90), hemi) * 0.56;

                vec3 litColor = uBaseColor.rgb * shadowTint * (
                    ambient +
                    vec3(1.0, 0.99, 0.96) * softKey * 0.56 +
                    vec3(0.80, 0.90, 1.0) * fillDiff * 0.20
                );

                // Soft velvet subsurface fuzz rim (clean at small 59dp-88dp overlay sizes)
                float ndv = max(dot(N, V), 0.0);
                float velvetFuzz = pow(1.0 - ndv, 1.75) * uFurStrength * 0.22;
                litColor += mix(uBaseColor.rgb, uRimColor, 0.55) * velvetFuzz;

                // Subtle bottom contact grounding AO near floor plane
                float groundAo = mix(0.88, 1.0, smoothstep(-0.52, -0.18, vWorldPos.y));
                litColor *= mix(1.0, groundAo, clamp(uContourStrength, 0.0, 1.0));

                // Specular highlight (crisp for eyes/beak/nose, soft satin for plush)
                vec3 H = normalize(keyDir + V);
                float spec = pow(max(dot(N, H), 0.0), max(uShininess, 2.0)) * uSpecular * (0.35 + 0.65 * keyDiff);
                litColor += vec3(1.0) * spec;

                // Soft plush Fresnel rim
                float fresnel = pow(1.0 - ndv, 2.5) * uFresnel * 0.44;
                litColor += uRimColor * fresnel;
                litColor += uEmissive;

                // Subtle silhouette contour darkening to separate overlapping same-color parts
                float contour = pow(1.0 - ndv, 3.0) * uContourStrength;
                litColor *= (1.0 - contour * 0.13);

                float a = uBaseColor.a;
                gl_FragColor = vec4(clamp(litColor, 0.0, 1.0) * a, a);
            }
        """

        private const val DISC_VERTEX_SHADER = """
            uniform mat4 uMvpMatrix;
            attribute vec3 aPosition;
            varying vec2 vUv;
            void main() {
                vUv = aPosition.xz;
                gl_Position = uMvpMatrix * vec4(aPosition, 1.0);
            }
        """

        private const val DISC_FRAGMENT_SHADER = """
            precision mediump float;
            uniform vec4 uColor;
            uniform float uRingMode;
            uniform float uTime;
            varying vec2 vUv;

            void main() {
                float dist = length(vUv);
                if (dist > 1.0) discard;
                float alpha;
                if (uRingMode < 0.5) {
                    // Soft grounded shadow disc
                    alpha = smoothstep(1.0, 0.08, dist);
                    alpha = alpha * alpha * uColor.a;
                } else if (uRingMode < 1.5) {
                    // Dual expanding sound/state aura ripples
                    float p1 = fract(uTime * 1.15);
                    float p2 = fract(uTime * 1.15 + 0.5);
                    float c1 = 0.40 + p1 * 0.52;
                    float c2 = 0.40 + p2 * 0.52;
                    float b1 = exp(-pow((dist - c1) / 0.10, 2.0)) * (1.0 - p1 * 0.78);
                    float b2 = exp(-pow((dist - c2) / 0.10, 2.0)) * (1.0 - p2 * 0.78);
                    alpha = clamp(b1 + b2, 0.0, 1.0) * uColor.a;
                } else {
                    // Crisp pulsing confirmation/error/thinking halo ring
                    float ringCenter = 0.72 + 0.08 * sin(uTime * 4.5);
                    float band = exp(-pow((dist - ringCenter) / 0.13, 2.0));
                    alpha = band * uColor.a;
                }
                gl_FragColor = vec4(uColor.rgb * alpha, alpha);
            }
        """

        private const val ORB_FRAGMENT_SHADER = """
            precision mediump float;
            uniform float uTime;
            uniform vec3 uAccent;
            uniform float uEnergy;
            varying vec3 vWorldNormal;
            varying vec3 vWorldPos;

            void main() {
                vec3 N = normalize(vWorldNormal);
                vec3 V = normalize(vec3(0.0, 0.28, 2.84) - vWorldPos);

                float swirl1 = sin(N.x * 4.2 + uTime * 2.1 + N.y * 2.4);
                float swirl2 = cos(N.z * 3.8 - uTime * 1.7 + N.x * 2.0);
                vec3 c1 = vec3(0.38, 0.72, 1.0);
                vec3 c2 = vec3(0.68, 0.45, 0.98);
                vec3 c3 = vec3(0.20, 0.88, 0.82);
                vec3 plasma = mix(c1, c2, swirl1 * 0.5 + 0.5);
                plasma = mix(plasma, c3, swirl2 * 0.5 + 0.5);
                plasma = mix(plasma, uAccent, 0.28 + uEnergy * 0.32);

                vec3 keyDir = normalize(vec3(0.45, 0.85, 0.70));
                vec3 H = normalize(keyDir + V);
                float spec = pow(max(dot(N, H), 0.0), 42.0) * 0.75;
                float fresnel = pow(1.0 - max(dot(N, V), 0.0), 2.1);

                vec3 color = plasma * (0.72 + 0.35 * max(dot(N, keyDir), 0.0))
                    + vec3(0.82, 0.94, 1.0) * fresnel * (0.65 + uEnergy * 0.35)
                    + vec3(1.0) * spec;

                float orbAlpha = 0.94;
                gl_FragColor = vec4(clamp(color, 0.0, 1.0) * orbAlpha, orbAlpha);
            }
        """
    }
}
