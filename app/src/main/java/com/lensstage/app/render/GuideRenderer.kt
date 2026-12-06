package com.lensstage.app.render

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.GLES30.*
import android.os.SystemClock
import android.util.Log
import com.lensstage.app.domain.*
import com.lensstage.app.state.SetState
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val WIDTH = 1024
private const val HEIGHT = 576
private const val SHADOW = 1024
private const val BATCH = 4

/** This context lives exclusively on the shutter worker. Its Pbuffer is independent of the SDK. */
internal class GuideRenderer(assets: AssetManager) {
    private val display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
    private val geometry = GuideGeometry(assets)
    private val pixels = ByteBuffer.allocateDirect(WIDTH*HEIGHT*4).order(ByteOrder.nativeOrder())
    private val bitmap = Bitmap.createBitmap(WIDTH,HEIGHT,Bitmap.Config.ARGB_8888)
    private val matteHeight = scopeBarPixels(WIDTH, HEIGHT)
    private val blackMatte by lazy { IntArray(WIDTH * matteHeight) { Color.BLACK } }
    private val encoded = ByteArrayOutputStream(256*1024)
    private var source: List<Prop>? = null
    private var draws = emptyList<Draw>()
    private var lights = emptyList<Light>()
    private var shadowTexture = 0
    private val framebuffer: Int
    private val color: Program
    private val depth: Program

    init {
        val v = IntArray(1)
        check(eglInitialize(display,v,0,v,0))
        val cfg = arrayOfNulls<EGLConfig>(1)
        val attrs = intArrayOf(EGL_RENDERABLE_TYPE,0x40,EGL_SURFACE_TYPE,EGL_PBUFFER_BIT,
            EGL_RED_SIZE,8,EGL_GREEN_SIZE,8,EGL_BLUE_SIZE,8,EGL_ALPHA_SIZE,8,EGL_DEPTH_SIZE,24,EGL_NONE)
        check(eglChooseConfig(display,attrs,0,cfg,0,1,v,0) && v[0]>0)
        val context = eglCreateContext(display,cfg[0],EGL_NO_CONTEXT,intArrayOf(EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE),0)
        val pbuffer = eglCreatePbufferSurface(display,cfg[0],intArrayOf(EGL_WIDTH,WIDTH,EGL_HEIGHT,HEIGHT,EGL_NONE),0)
        check(eglMakeCurrent(display,pbuffer,pbuffer,context))
        depth = Program(DEPTH_VERTEX,DEPTH_FRAGMENT)
        color = Program(VERTEX,FRAGMENT)
        glGenFramebuffers(1,v,0)
        framebuffer = v[0]
        glEnable(GL_DEPTH_TEST)
        Log.i("LensStageGuide","EGL backend ${glGetString(GL_RENDERER)} / ${glGetString(GL_VERSION)}")
    }

    private data class Light(val prop: Prop,val projection: FloatArray,val forward: V3)
    private fun rebuild(props: List<Prop>) {
        draws = geometry.compile(props)
        lights = props.filter { it.lamp != null && it.lamp.intensity>0f }.map {
            val m = transform(it.position,it.rotation)
            val beam = checkNotNull(it.lamp).beam
            Light(it,times(projection(beam.outerAngle, 1f, SPOT_NEAR, SPOT_RANGE),inverse(m)),V3(-m[8],-m[9],-m[10]))
        }
        if (shadowTexture != 0) glDeleteTextures(1,intArrayOf(shadowTexture),0)
        val id = IntArray(1)
        glGenTextures(1,id,0)
        shadowTexture = id[0]
        glBindTexture(GL_TEXTURE_2D_ARRAY,shadowTexture)
        glTexStorage3D(GL_TEXTURE_2D_ARRAY,1,GL_DEPTH_COMPONENT24,SHADOW,SHADOW,maxOf(1,lights.size))
        glTexParameteri(GL_TEXTURE_2D_ARRAY,GL_TEXTURE_MIN_FILTER,GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D_ARRAY,GL_TEXTURE_MAG_FILTER,GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D_ARRAY,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D_ARRAY,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_2D_ARRAY,GL_TEXTURE_COMPARE_MODE,GL_COMPARE_REF_TO_TEXTURE)
        glTexParameteri(GL_TEXTURE_2D_ARRAY,GL_TEXTURE_COMPARE_FUNC,GL_LEQUAL)
        glBindFramebuffer(GL_FRAMEBUFFER,framebuffer)
        glDrawBuffers(1,intArrayOf(GL_NONE),0)
        glReadBuffer(GL_NONE)
        glViewport(0,0,SHADOW,SHADOW)
        glUseProgram(depth.id)
        glEnable(GL_POLYGON_OFFSET_FILL)
        glPolygonOffset(1.5f,3f)
        lights.forEachIndexed { i, light ->
            glFramebufferTextureLayer(GL_FRAMEBUFFER,GL_DEPTH_ATTACHMENT,shadowTexture,0,i)
            check(glCheckFramebufferStatus(GL_FRAMEBUFFER)==GL_FRAMEBUFFER_COMPLETE)
            glClear(GL_DEPTH_BUFFER_BIT)
            draws.filter { it.casts }.forEach { d ->
                depth.mat("vpModel",times(light.projection,d.model))
                d.mesh.draw()
            }
        }
        glDisable(GL_POLYGON_OFFSET_FILL)
        glBindFramebuffer(GL_FRAMEBUFFER,0)
        source = props
    }

    fun png(state: SetState): ByteArray {
        // The archived mesh and light settings are the final scene; growth is confined to ECS transforms.
        if (source !== state.props) rebuild(state.props)
        val c = state.camera
        val view = inverse(transform(c.position,V3(c.pitch,c.yaw,c.roll)))
        val vp = times(projection(verticalFov(state.focal),16f/9, CAMERA_NEAR, CAMERA_FAR),view)
        glViewport(0,0,WIDTH,HEIGHT)
        glClearColor(.025f,.03f,.04f,1f)
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        glUseProgram(color.id)
        color.mat("vp",vp)
        glActiveTexture(GL_TEXTURE0)
        glBindTexture(GL_TEXTURE_2D_ARRAY,shadowTexture)
        glUniform1i(color.loc("shadowMap"),0)
        glDepthFunc(GL_LEQUAL)
        for (start in 0 until maxOf(1,lights.size) step BATCH) {
            val n = minOf(BATCH,lights.size-start)
            glUniform1i(color.loc("count"),n)
            glUniform1i(color.loc("first"),start)
            for (j in 0 until n) {
                val light = lights[start+j]
                val p = light.prop
                val lamp = checkNotNull(p.lamp)
                color.mat("lightVP[$j]",light.projection)
                glUniform3f(color.loc("lightPos[$j]"),p.position.x,p.position.y,p.position.z)
                glUniform3f(color.loc("axis[$j]"),light.forward.x,light.forward.y,light.forward.z)
                glUniform2f(color.loc("beamAngles[$j]"), lamp.beam.innerAngle, lamp.beam.outerAngle)
                val rgb = lamp.rgb
                glUniform4f(color.loc("gel[$j]"),rgb.x,rgb.y,rgb.z,lamp.intensity / 1000f)
            }
            if (start>0) { glEnable(GL_BLEND); glBlendFunc(GL_ONE,GL_ONE) }
            draws.forEach {
                color.mat("model",it.model)
                glUniform1f(color.loc("shade"),it.shade)
                glUniform1i(color.loc("studioSurface"),if(it.casts) 0 else 1)
                val cTint = it.color
                if (cTint != null) {
                    glUniform3f(color.loc("tint"), 0.65f + 0.35f * cTint.x, 0.65f + 0.35f * cTint.y, 0.65f + 0.35f * cTint.z)
                } else {
                    glUniform3f(color.loc("tint"), 1f, 1f, 1f)
                }
                glUniform1f(color.loc("emissive"), it.emissive)
                it.mesh.draw()
            }
        }
        glDisable(GL_BLEND)
        pixels.clear()
        glReadPixels(0,0,WIDTH,HEIGHT,GL_RGBA,GL_UNSIGNED_BYTE,pixels)
        check(glGetError()==GL_NO_ERROR) { "OpenGL guide render failed" }
        pixels.rewind()
        bitmap.copyPixelsFromBuffer(pixels)
        if (state.aspectScope) {
            bitmap.setPixels(blackMatte, 0, WIDTH, 0, 0, WIDTH, matteHeight)
            bitmap.setPixels(blackMatte, 0, WIDTH, 0, HEIGHT - matteHeight, WIDTH, matteHeight)
        }
        encoded.reset()
        check(bitmap.compress(Bitmap.CompressFormat.PNG,100,encoded))
        return encoded.toByteArray()
    }

    private class Program(vs: String,fs: String) {
        val id = glCreateProgram()
        private val uniforms = mutableMapOf<String,Int>()
        init {
            for ((type,src) in listOf(GL_VERTEX_SHADER to vs,GL_FRAGMENT_SHADER to fs)) {
                val shader = glCreateShader(type)
                glShaderSource(shader,src)
                glCompileShader(shader)
                val ok=IntArray(1)
                glGetShaderiv(shader,GL_COMPILE_STATUS,ok,0)
                check(ok[0]!=0) { glGetShaderInfoLog(shader) }
                glAttachShader(id,shader)
                glDeleteShader(shader)
            }
            glLinkProgram(id)
            val ok=IntArray(1)
            glGetProgramiv(id,GL_LINK_STATUS,ok,0)
            check(ok[0]!=0) { glGetProgramInfoLog(id) }
        }
        fun loc(name: String) = uniforms.getOrPut(name) { glGetUniformLocation(id,name) }
        fun mat(name: String,m: FloatArray) = glUniformMatrix4fv(loc(name),1,false,m,0)
    }

    private companion object {
        const val DEPTH_VERTEX = """#version 300 es
layout(location=0) in vec3 position;
uniform mat4 vpModel;
void main(){ gl_Position = vpModel * vec4(position,1.0); }"""
        const val DEPTH_FRAGMENT = """#version 300 es
precision highp float;
void main(){}"""
        const val VERTEX = """#version 300 es
layout(location=0) in vec3 position;
layout(location=1) in vec3 normal;
uniform mat4 model, vp;
out vec3 point, norm;
void main(){
    vec4 world = model * vec4(position,1.);
    point = world.xyz;
    norm = transpose(inverse(mat3(model))) * normal;
    gl_Position = vp * world;
    gl_Position.y *= -1.; // readPixels row zero becomes the PNG top row.
}"""
        const val FRAGMENT = """#version 300 es
precision highp float;
precision highp sampler2DArrayShadow;
in vec3 point,norm;
uniform float shade,emissive;
uniform vec3 tint;
uniform int count,first,studioSurface;
uniform vec3 lightPos[4],axis[4];
uniform vec2 beamAngles[4];
uniform vec4 gel[4];
uniform mat4 lightVP[4];
uniform sampler2DArrayShadow shadowMap;
out vec4 result;
void main(){
    vec3 n = normalize(norm);
    float fill=max(dot(n,normalize(vec3(-.31,.74,.60))),0.);
    vec3 base=studioSurface==1 ? vec3(shade*shade*(.14+.22*fill)) :
        shade*(.014+sqrt(fill)*vec3(.52,.54,.57))*tint;
    vec3 direct=vec3(0.);
    for(int i=0;i<count;i++){
        vec3 delta=lightPos[i]-point;
        float dist=length(delta);
        vec3 dir=delta/max(dist,.0001);
        // The SDK exposes full cone angles.
        vec2 limits=cos(radians(beamAngles[i]*.5));
        float cone=clamp((dot(-dir,axis[i])-limits.y)/(limits.x-limits.y),0.,1.);
        vec4 h=lightVP[i]*vec4(point,1.);
        vec3 uvz=h.xyz/h.w*.5+.5;
        if(h.w<=0. || any(lessThan(uvz,vec3(0.))) || any(greaterThan(uvz,vec3(1.)))) continue;
        float visibility=texture(shadowMap,vec4(uvz.xy,float(first+i),uvz.z-.00055));
        direct += pow(gel[i].rgb,vec3(2.2))*gel[i].a*pow(cone,4.)*visibility*max(dot(n,dir),0.)/max(.1,dist*dist);
    }
    vec3 glow = (first==0 ? emissive * mix(vec3(0.88), tint, 0.5) * 0.85 : vec3(0.));
    result=vec4((first==0 ? base : vec3(0.)) + shade*.92*sqrt(direct)*tint + glow,1.);
}"""
    }
}
