package dev.kxnar.bta.vulkan;

import static java.lang.Math.floor;
import static org.lwjgl.util.shaderc.Shaderc.*;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import net.minecraft.client.render.renderer.GLRenderer;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryStack;

/**
 * BTA's terrain material without the work it repeats for every vertex and pixel:
 * matrix products, light directions while lighting is off, and the way back from
 * a pixel to its distance. Only stands in for BTA's own shader, never a pack's.
 */
final class TerrainShaders {
    private TerrainShaders() {}

    private static final String VERTEX = "95276fb48a46e0a6217b20b396f77a1291dd4685dc7a9ef452da642709cb5849",
            FRAGMENT = "060f16b14daa23bc4b0aefe7fdd2cd61ca2d814cca75e0a29f342ea74927f4eb";
    private static final boolean OFF = Boolean.getBoolean("btaopt.disable.ground");
    // Joined faces are drawn with their own coordinates in the picture, which moves some pixels at the edges of blocks.
    private static final boolean GREEDY = Boolean.getBoolean("btaopt.greedy");
    private static volatile boolean linked;

    static boolean greedyReady() {
        return linked && !OFF && GREEDY;
    }

    static String digest(String text) {
        try {
            var bytes = text.replace("\r", "").strip().getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    /** A program that shares the texture units of BTA's, or null. */
    static ShaderProgram link(MemoryStack stack, ShaderProgram program) {
        if (OFF || program.stages.size() != 2) return null;
        for (var stage : program.stages)
            if (!digest(stage.source).equals(stage.index() == ShaderProgram.VERTEX ? VERTEX : FRAGMENT)) return null;
        var g = new ShaderProgram(program.textureUnits);
        g.name = "ground";
        g.uniformBytes = SIZE;
        g.textureCount = program.textureCount;
        String head = "#version 450\n" + BLOCK;
        String images = "";
        for (String name : new String[] {"colortex", "lighttex", "emissivetex", "colormasktex"})
            images += "layout(binding=" + program.textureBinding(name) + ") uniform sampler2D " + name + ";\n";
        g.packetModule = ShaderCache.module(stack, head + VERTICES, shaderc_vertex_shader, "ground");
        g.fragmentSource = head + images + PIXELS;
        g.modules[ShaderProgram.FRAGMENT] =
                ShaderCache.module(stack, g.fragmentSource, shaderc_fragment_shader, "ground");
        g.identity = ShaderProgram.hash(head + VERTICES + g.fragmentSource);
        linked = true;
        return g;
    }

    private static final int SIZE = 192 + 96 + 32 + 16 * TerrainRenderer.REGIONS;
    static final String BLOCK = """
        layout(std140,binding=0) uniform Ground {
            mat4 matrix;
            vec4 ray;
            vec4 tint;
            vec4 fog;
            float fogBias,scale,density,strength;
            vec4 ambient;
            vec4 sun;
            vec4 moon;
            float alphaTest;
            int mode;
            uint compactAt,countAt;
            vec4 faceLight[6];
            vec4 atlasGrid;
            uvec4 waterCompact;
            vec4 regions[32];
        };
        """;

    private static final Matrix4d product = new Matrix4d(), part = new Matrix4d();

    /** Nothing but the picture decides whether a pixel is there. A quarter of it is still at the corner of a face. */
    static boolean opaque;
    /** Active fog mode (0=linear, 1=exp, 2=exp2) and whether lightmap strength is 1.0. */
    static int fogMode;

    static boolean fullLight;

    /**
     * Fill in what the pair needs from BTA's current state.
     * @return false if BTA's own shader has to be used
     */
    static boolean fill(ShaderProgram program, ShaderProgram g, int height, Vector3d camera) {
        if (PictureComparison.withoutShortcuts()) return false;
        Matrix4fc proj = GLRenderer.projectionM4f();
        // Distance follows from the pixel and w only in an ordinary perspective.
        if (proj.m23() != -1
                || proj.m33() != 0
                || proj.m03() != 0
                || proj.m13() != 0
                || proj.m01() != 0
                || proj.m02() != 0
                || proj.m10() != 0
                || proj.m12() != 0
                || proj.m30() != 0
                || proj.m31() != 0) return false;
        ByteBuffer from = program.uniforms, to = g.uniforms;
        var at = program.uniformLocations;
        int diffuse = at.get("lightSourceDiffuse1"),
                ambient = at.get("lightModelAmbient"),
                color = at.get("uColor"),
                view = at.get("uViewPortSize");
        // Light only depends on the direction of a face unless normals are stretched.
        int normals = at.get("normalTransform");
        Matrix4fc model = GLRenderer.modelM4f();
        boolean identity = isIdentity(from, normals) && (model.properties() & Matrix4fc.PROPERTY_IDENTITY) != 0;
        if (!identity) {
            for (int i = 0; i < 16; i++) cells[i] = from.getFloat(normals + 4 * i);
            turn.set(cells).mul(model).setTranslation(0, 0, 0);
            if (!rigid()) return false;
        }
        var fogBlock = OpenGlState.uniformBuffers[program.blockSlots[1]];
        if (fogBlock == null || fogBlock.contents == null) return false;
        int fog = OpenGlState.uniformOffsets[program.blockSlots[1]];
        ByteBuffer f = fogBlock.contents;

        product.set(proj).mul(part.set(GLRenderer.viewM4f()));
        if (!identity) product.mul(part.set(model));
        // Whole blocks are subtracted in the shader, where they are exact.
        product.translate(floor(camera.x) - camera.x, floor(camera.y) - camera.y, floor(camera.z) - camera.z);
        // JOML may only touch direct buffers, which these are not.
        product.get(cells);
        for (int i = 0; i < 16; i++) to.putFloat(4 * i, cells[i]);
        // Pixel to view direction with z=-1, in GL's pixel rows.
        float w = from.getFloat(view), h = from.getFloat(view + 4);
        double sx = 2 / (double) w / proj.m00(), ox = (proj.m20() - 1) / (double) proj.m00();
        double sy = 2 / (double) h / proj.m11(), oy = (proj.m21() - 1) / (double) proj.m11();
        if (height > 0) {
            oy += sy * height;
            sy = -sy;
        }
        to.putFloat(64, (float) sx)
                .putFloat(68, (float) sy)
                .putFloat(72, (float) ox)
                .putFloat(76, (float) oy);
        float tr = from.getFloat(color),
                tg = from.getFloat(color + 4),
                tb = from.getFloat(color + 8),
                ta = from.getFloat(color + 12);
        to.putFloat(80, tr).putFloat(84, tg).putFloat(88, tb).putFloat(92, ta);
        for (int i = 0; i < 16; i += 4) to.putFloat(96 + i, f.getFloat(fog + i));
        float start = f.getFloat(fog + 20), end = f.getFloat(fog + 24), invSpan = 1 / (end - start);
        float lStr = from.getFloat(at.get("uLightMapStrength"));
        to.putFloat(112, -start * invSpan)
                .putFloat(116, invSpan)
                .putFloat(120, f.getFloat(fog + 28))
                .putFloat(124, lStr);
        float ar = from.getFloat(ambient), ag = from.getFloat(ambient + 4), ab = from.getFloat(ambient + 8);
        to.putFloat(128, ar).putFloat(132, ag).putFloat(136, ab);
        // dot(turn*n,light)=dot(n,transposed*light), with the brightness of the lights in w.
        light(at.get("lightSourcePosition1"), from, to, 144, identity);
        float sx1 = way.x, sy1 = way.y, sz1 = way.z;
        light(at.get("lightSourcePosition2"), from, to, 160, identity);
        float sx2 = way.x, sy2 = way.y, sz2 = way.z;
        float bright = from.getFloat(diffuse);
        if (from.getFloat(diffuse + 4) != bright || from.getFloat(diffuse + 8) != bright) return false;
        to.putFloat(156, bright);
        fogMode = f.getInt(fog + 16);
        fullLight = lStr == 1f;
        to.putFloat(176, from.getFloat(at.get("uAlphaTest"))).putInt(180, fogMode);
        to.putInt(184, VulkanRenderer.terrain.compactAt()).putInt(188, VulkanRenderer.terrain.countAt());
        // Precompute directional lighting for all 6 axis-aligned normals (-X,+X,-Y,+Y,-Z,+Z).
        for (int face = 0; face < 6; face++) {
            float d1 = face < 2
                    ? (face == 0 ? -sx1 : sx1)
                    : face < 4 ? (face == 2 ? -sy1 : sy1) : (face == 4 ? -sz1 : sz1);
            float d2 = face < 2
                    ? (face == 0 ? -sx2 : sx2)
                    : face < 4 ? (face == 2 ? -sy2 : sy2) : (face == 4 ? -sz2 : sz2);
            float add = bright * (java.lang.Math.max(0f, d1) + java.lang.Math.max(0f, d2));
            int off = 192 + face * 16;
            to.putFloat(off, tr * java.lang.Math.max(0f, java.lang.Math.min(1f, ar + add)))
                    .putFloat(off + 4, tg * java.lang.Math.max(0f, java.lang.Math.min(1f, ag + add)))
                    .putFloat(off + 8, tb * java.lang.Math.max(0f, java.lang.Math.min(1f, ab + add)))
                    .putFloat(off + 12, 0f);
        }
        int cols = VulkanRenderer.terrain.atlasCols(), rows = VulkanRenderer.terrain.atlasRows();
        to.putFloat(288, cols)
                .putFloat(292, rows)
                .putFloat(296, cols > 0 ? 1f / cols : 0f)
                .putFloat(300, rows > 0 ? 1f / rows : 0f);
        to.putInt(304, VulkanRenderer.terrain.waterCompactAt())
                .putInt(308, VulkanRenderer.terrain.waterCountAt())
                .putInt(312, 0)
                .putInt(316, 0);
        VulkanRenderer.terrain.region(to, 320, camera);
        opaque = ta == 1 && to.getFloat(176) <= 0.25f;
        g.uniformsChanged = true;
        return true;
    }

    private static boolean isIdentity(ByteBuffer from, int at) {
        return from.getFloat(at) == 1f
                && from.getFloat(at + 4) == 0f
                && from.getFloat(at + 8) == 0f
                && from.getFloat(at + 16) == 0f
                && from.getFloat(at + 20) == 1f
                && from.getFloat(at + 24) == 0f
                && from.getFloat(at + 32) == 0f
                && from.getFloat(at + 36) == 0f
                && from.getFloat(at + 40) == 1f;
    }

    private static final Matrix4f turn = new Matrix4f(),
            back = new Matrix4f(),
            square = new Matrix4f(),
            one = new Matrix4f();

    private static boolean rigid() {
        return square.set(turn.transpose(back)).mul(turn).equals(one, 1e-4f);
    }

    private static final float[] cells = new float[16];
    private static final Vector3f way = new Vector3f();

    private static void light(int at, ByteBuffer from, ByteBuffer to, int dest, boolean identity) {
        way.set(from.getFloat(at), from.getFloat(at + 4), from.getFloat(at + 8));
        if (!identity) back.transformDirection(way);
        to.putFloat(dest, way.x).putFloat(dest + 4, way.y).putFloat(dest + 8, way.z);
    }

    // See MeshPacketEncoder for the layout. Shade and light are bytes, as in BTA's vertices.
    private static final String VERTICES = """
        layout(std430,binding=12) readonly buffer TerrainPackets { uvec4 words[]; };
        layout(location=0) out vec4 where;
        layout(location=1) out float vShade;
        layout(location=2) flat out uvec2 meta;
        layout(location=3) flat out vec3 lit;
        invariant gl_Position;
        void main() {
            uint base=uint(gl_InstanceIndex)&0x03ffffffu,i=uint(gl_VertexIndex)>>2u,k=uint(gl_VertexIndex)&3u;
            uint light,shade,n,flags,rgb,nf,su=1u,sv=1u,tileBits=0u;
            vec3 pos;
            if (gl_InstanceIndex<0) {
                uvec4 quad=words[base+i];
                uint mAxis=(quad.y>>28u)&3u;
                uint at=base+(quad.y&0x000fffffu)+2u*k;
                uvec4 a=words[at],b=words[at+1u];
                vec3 off=uintBitsToFloat(a.xyz);
                flags=(b.w&15u)|4u;
                nf=(b.w>>4u)&7u;
                vec2 uvRaw=uintBitsToFloat(b.yz);
                bool hasTile=(b.w&128u)!=0u && atlasGrid.x>0.0;
                uint tx=(b.w>>8u)&63u,ty=(b.w>>16u)&31u;
                if (hasTile) tileBits=0x80000000u|(tx<<20u)|(ty<<26u);
                if (mAxis!=0u) {
                    uint mw=((quad.y>>20u)&15u)+1u,mh=((quad.y>>24u)&15u)+1u;
                    // Tiny outward pad along merged tangent axes closes subpixel T-junction cracks.
                    const float pad=1.0/512.0;
                    if (mAxis==1u) {
                        off.y=off.y==0.0?-pad:float(mw)+pad;
                        off.z=off.z==0.0?-pad:float(mh)+pad;
                    } else if (mAxis==2u) {
                        off.x=off.x==0.0?-pad:float(mw)+pad;
                        off.z=off.z==0.0?-pad:float(mh)+pad;
                    } else {
                        off.x=off.x==0.0?-pad:float(mw)+pad;
                        off.y=off.y==0.0?-pad:float(mh)+pad;
                    }
                    bool uW=(quad.y&0x40000000u)!=0u;
                    su=uW?mw:mh; sv=uW?mh:mw;
                    vec2 loc=uvRaw*atlasGrid.xy-vec2(float(tx),float(ty));
                    where.xy=loc*vec2(float(su),float(sv));
                    flags|=8u;
                } else {
                    where.xy=uvRaw;
                }
                precise vec3 p=vec3(ivec3(uvec3(quad.x,quad.x>>10u,quad.x>>20u)&1023u)-16)+off;
                pos=p;
                rgb=a.w&0x00ffffffu;
                n=(a.w>>24u)|(b.x<<8u);
                shade=(quad.z>>(8u*k))&255u;
                light=(quad.w>>(8u*k))&255u;
            } else {
                uvec4 head=words[base];
                uvec4 pair=words[base+head.w+(i>>1u)];
                uvec2 quad=(i&1u)==0u?pair.xy:pair.zw;
                uvec4 corner=words[base+1u+24u*(((quad.x>>12u)&255u)-1u)+4u*((quad.x>>20u)&7u)+k];
                uint bits=corner.z>>(3u*k);
                pos=vec3(ivec3(head.xyz)+ivec3(uvec3(quad.x,quad.x>>8u,quad.x>>4u)&15u)+ivec3(uvec3(bits,bits>>1u,bits>>2u)&1u));
                rgb=0x00ffffffu;
                where.xy=uintBitsToFloat(corner.xy);
                n=corner.w;
                flags=(corner.w>>24u)&1u;
                nf=(corner.w>>25u)&7u;
                if ((corner.z&4096u)!=0u && atlasGrid.x>0.0) {
                    uint tx=(corner.z>>16u)&63u,ty=(corner.z>>24u)&31u;
                    tileBits=0x80000000u|(tx<<20u)|(ty<<26u);
                }
                shade=(1u+((quad.x>>(23u+2u*k))&3u))*255u/4u;
                light=(quad.y>>(8u*k))&255u;
            }
            vShade=float(shade)*(1.0/256.0);
            where.zw=vec2(float(light&15u)+0.5,float(light>>4u)+0.5)*(1.0/16.0);
            if (nf<6u) {
                lit=faceLight[nf].rgb;
            } else {
                vec3 normal=normalize(vec3(bitfieldExtract(ivec3(int(n),int(n>>8u),int(n>>16u)),0,8)));
                lit=tint.rgb*clamp(ambient.rgb+sun.w*(max(0.0,dot(normal,sun.xyz))+max(0.0,dot(normal,moon.xyz))),0.0,1.0);
            }
            meta=uvec2(rgb|(flags<<24u)|((su-1u)<<28u),((sv-1u)<<16u)|tileBits);
            gl_Position=matrix*vec4(pos+regions[uint(gl_InstanceIndex)>>26u&31u].xyz,1.0);
        }
        """;

    private static final String PIXELS =
            """
            layout(push_constant) uniform Screen { CONSTANTS };
            layout(constant_id=0) const int btaMode=0;
            // Only for what has no holes.
            layout(constant_id=5) const int btaWhole=0;
            // Bit 0: trust per-quad emissive/mask flags; Bit 1: alpha comes from colortex alone;
            // Bit 2: may contain merged quads; Bit 3: atlas mipmaps active; Bit 4: lightmap strength == 1.0;
            // Bits 5..6: fog mode (0=linear, 1=exp, 2=exp2, 3=dynamic).
            layout(constant_id=6) const int btaFast=0;
            layout(location=0) in vec4 where;
            layout(location=1) in float vShade;
            layout(location=2) flat in uvec2 meta;
            layout(location=3) flat in vec3 lit;
            layout(location=0) out vec4 FragColor;
            void main() {
                uint flags=(meta.x>>24u)&15u;
                bool merged=(btaFast&4)!=0 && (flags&8u)!=0u;
                vec2 uv=where.xy,dx=vec2(0.0),dy=vec2(0.0);
                if (merged && (meta.y&0x80000000u)!=0u) {
                    vec2 tileLo=vec2(float((meta.y>>20u)&63u),float((meta.y>>26u)&31u))*atlasGrid.zw;
                    vec2 span=vec2(float(((meta.x>>28u)&15u)+1u),float(((meta.y>>16u)&15u)+1u));
                    const vec2 eps=vec2(1.0/1024.0);
                    vec2 loc=clamp(where.xy,eps,span-eps);
                    uv=tileLo+clamp(fract(loc),eps,1.0-eps)*atlasGrid.zw;
                    if ((btaFast&8)!=0) {
                        dx=dFdx(where.xy)*atlasGrid.zw;
                        dy=dFdy(where.xy)*atlasGrid.zw;
                    }
                }
                bool useGrad=(btaFast&12)==12 && merged;
                vec4 texel=useGrad?textureGrad(colortex,uv,dx,dy):texture(colortex,uv);
                if (btaWhole==0 && (btaFast&2)!=0 && texel.a<alphaTest) discard;
                bool hasGlow=(btaFast&1)==0 || (flags&1u)!=0u;
                vec2 glow=vec2(0.0);
                if (hasGlow) {
                    glow=useGrad?textureGrad(emissivetex,uv,dx,dy).xy:texture(emissivetex,uv).xy;
                }
                vec4 lightRaw=texture(lighttex,hasGlow?max(where.zw,glow):where.zw);
                vec4 light=(btaFast&16)!=0?lightRaw:mix(vec4(1.0),lightRaw,strength);
                float alpha=btaWhole!=0?1.0:texel.a*tint.a*light.a;
                if (btaWhole==0 && (btaFast&2)==0 && alpha<alphaTest) discard;
                float shade=hasGlow?mix(1.0,vShade,1.0-max(glow.x,glow.y)):vShade;
                vec3 c=texel.rgb*shade*light.rgb*lit;
                if ((btaFast&1)!=0?(flags&2u)!=0u:(flags&4u)!=0u) {
                    float m=useGrad?textureGrad(colormasktex,uv,dx,dy).r:texture(colormasktex,uv).r;
                    vec3 col=vec3(meta.x&255u,(meta.x>>8u)&255u,(meta.x>>16u)&255u)*(1.0/255.0);
                    c*=mix(vec3(1.0),col,m);
                }
                float d=length(vec3(gl_FragCoord.xy*ray.xy+ray.zw,1.0))/gl_FragCoord.w,f;
                int fm=(btaFast>>5)&3;
                if (fm==0) f=clamp(d*scale+fogBias,0.0,1.0);
                else if (fm==1) f=1.0-clamp(exp(-density*d),0.0,1.0);
                else if (fm==2) f=1.0-clamp(exp2(density*d*density*d*-1.442695),0.0,1.0);
                else {
                    if (mode==0) f=clamp(d*scale+fogBias,0.0,1.0);
                    else if (mode==1) f=1.0-clamp(exp(-density*d),0.0,1.0);
                    else f=1.0-clamp(exp2(density*d*density*d*-1.442695),0.0,1.0);
                }
                c=mix(c,fog.rgb,f);
                if (btaMode!=0) {
                    vec4 g=vec4(clamp(c,0.0,1.0),btaMode==1?1.0:0.0);
                    c=vec3(dot(btaGrade[0],g),dot(btaGrade[1],g),dot(btaGrade[2],g));
                }
                FragColor=vec4(c,alpha);
                btaFinish();
            }
            """.replace("CONSTANTS", GammaCurve.CONSTANTS).replace("void main()", GammaCurve.CODE + "void main()");
}
