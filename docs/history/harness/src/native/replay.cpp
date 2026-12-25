// Optional isolated desktop Vulkan comparison. All transfers, including the full
// arena and the atlas mip chains, are charged to this one diagnostic draw.
#define GL_GLEXT_PROTOTYPES
#include <GL/glcorearb.h>
#include <vulkan/vulkan.h>
#include <shaderc/shaderc.hpp>
#include <jni.h>
#include <algorithm>
#include <array>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cmath>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
void require(bool ready, const char* message) {
    if (!ready) throw std::runtime_error(message);
}
#define VK(call) require((call)==VK_SUCCESS,#call)

std::string text(JNIEnv* env,jstring str) {
    auto chars=env->GetStringUTFChars(str,nullptr);
    require(chars,"source");
    std::string result(chars);
    env->ReleaseStringUTFChars(str,chars);
    return result;
}

GLint state(GLenum name) {
    GLint result=0;
    glGetIntegerv(name,&result);
    return result;
}

struct Image {
    VkImage handle{};
    VkDeviceMemory memory{};
    VkImageView view{};
    VkSampler sampler{};
    VkImageAspectFlags aspect{};
    VkFormat format{};
    uint32_t width{},height{};
    std::vector<VkBufferImageCopy> copies;
};

struct Replay {
    VkInstance instance{};
    VkPhysicalDevice gpu{};
    VkPhysicalDeviceProperties properties{};
    VkDevice device{};
    VkQueue queue{};
    uint32_t family{};
    VkCommandPool pool{};
    VkCommandBuffer cmd{};
    VkBuffer buffer{};
    VkDeviceMemory memory{};
    uint8_t* mapped{};
    static constexpr VkDeviceSize limit=192u<<20;
    VkDeviceSize cursor=0;
    std::array<Image,6> images{};
    VkShaderModule shaders[2]{};
    VkDescriptorSetLayout setLayout{};
    VkPipelineLayout layout{};
    VkDescriptorPool descriptors{};
    VkDescriptorSet set{};
    VkPipeline pipeline{};
    bool submitted=false;
    GLint depthBits=0;

    Replay()=default;
    Replay(const Replay&)=delete;
    ~Replay() {
        if (device) {
            if (submitted) vkDeviceWaitIdle(device);
            vkDestroyCommandPool(device,pool,nullptr);
            vkDestroyPipeline(device,pipeline,nullptr);
            vkDestroyPipelineLayout(device,layout,nullptr);
            vkDestroyDescriptorPool(device,descriptors,nullptr);
            vkDestroyDescriptorSetLayout(device,setLayout,nullptr);
            for (auto s:shaders) vkDestroyShaderModule(device,s,nullptr);
            for (auto& i:images) {
                vkDestroySampler(device,i.sampler,nullptr);
                vkDestroyImageView(device,i.view,nullptr);
                vkDestroyImage(device,i.handle,nullptr);
                vkFreeMemory(device,i.memory,nullptr);
            }
            if (mapped) vkUnmapMemory(device,memory);
            vkDestroyBuffer(device,buffer,nullptr);
            vkFreeMemory(device,memory,nullptr);
            vkDestroyDevice(device,nullptr);
        }
        if (instance) vkDestroyInstance(instance,nullptr);
    }

    void select() {
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        app.pApplicationName="Terrain replay";
        app.apiVersion=VK_API_VERSION_1_3;
        VkInstanceCreateInfo ci{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
        ci.pApplicationInfo=&app;
        VK(vkCreateInstance(&ci,nullptr,&instance));
        uint32_t count=0;
        VK(vkEnumeratePhysicalDevices(instance,&count,nullptr));
        std::vector<VkPhysicalDevice> devices(count);
        VK(vkEnumeratePhysicalDevices(instance,&count,devices.data()));
        for (auto physical:devices) {
            vkGetPhysicalDeviceProperties(physical,&properties);
            if (properties.apiVersion<VK_API_VERSION_1_3 ||
                    (properties.deviceType!=VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU &&
                     properties.deviceType!=VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU)) continue;
            uint32_t extCount=0;
            VK(vkEnumerateDeviceExtensionProperties(physical,nullptr,&extCount,nullptr));
            std::vector<VkExtensionProperties> extensions(extCount);
            VK(vkEnumerateDeviceExtensionProperties(physical,nullptr,&extCount,extensions.data()));
            const char* extension=VK_EXT_DEPTH_CLIP_CONTROL_EXTENSION_NAME;
            if (std::none_of(extensions.begin(),extensions.end(),[&](const auto& e){
                    return std::strcmp(e.extensionName,extension)==0; })) continue;
            VkPhysicalDeviceDepthClipControlFeaturesEXT clip{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DEPTH_CLIP_CONTROL_FEATURES_EXT};
            VkPhysicalDeviceDynamicRenderingFeatures dynamic{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_FEATURES,&clip};
            VkPhysicalDeviceFeatures2 f{VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2,&dynamic};
            vkGetPhysicalDeviceFeatures2(physical,&f);
            if (!clip.depthClipControl || !dynamic.dynamicRendering || !f.features.multiDrawIndirect || !f.features.drawIndirectFirstInstance ||
                    properties.limits.maxStorageBufferRange<(64u<<20)) continue;
            uint32_t n=0;
            vkGetPhysicalDeviceQueueFamilyProperties(physical,&n,nullptr);
            std::vector<VkQueueFamilyProperties> families(n);
            vkGetPhysicalDeviceQueueFamilyProperties(physical,&n,families.data());
            for (family=0;family<n;family++) if (families[family].queueFlags&VK_QUEUE_GRAPHICS_BIT) break;
            if (family==n) continue;
            gpu=physical;
            float priority=1;
            VkDeviceQueueCreateInfo q{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
            q.queueFamilyIndex=family;
            q.queueCount=1;
            q.pQueuePriorities=&priority;
            VkDeviceCreateInfo dev{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,&dynamic};
            VkPhysicalDeviceFeatures enabled{};
            enabled.multiDrawIndirect=enabled.drawIndirectFirstInstance=VK_TRUE;
            dev.enabledExtensionCount=1;
            dev.ppEnabledExtensionNames=&extension;
            dev.pEnabledFeatures=&enabled;
            dev.pQueueCreateInfos=&q;
            dev.queueCreateInfoCount=1;
            VK(vkCreateDevice(gpu,&dev,nullptr,&device));
            vkGetDeviceQueue(device,family,0,&queue);
            return;
        }
        throw std::runtime_error("no Vulkan 1.3 graphics queue with dynamic rendering and indirect draws");
    }

    void allocate(VkDeviceMemory& dst,VkMemoryRequirements req,VkMemoryPropertyFlags flags) {
        VkPhysicalDeviceMemoryProperties m;
        vkGetPhysicalDeviceMemoryProperties(gpu,&m);
        for (uint32_t i=0;i<m.memoryTypeCount;i++) {
            if ((req.memoryTypeBits&(1u<<i)) && (m.memoryTypes[i].propertyFlags&flags)==flags) {
                VkMemoryAllocateInfo a{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
                a.memoryTypeIndex=i;
                a.allocationSize=req.size;
                VK(vkAllocateMemory(device,&a,nullptr,&dst));
                return;
            }
        }
        throw std::runtime_error("no matching Vulkan memory type");
    }

    void stage() {
        VkBufferCreateInfo b{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
        b.size=limit;
        b.usage=VK_BUFFER_USAGE_STORAGE_BUFFER_BIT|VK_BUFFER_USAGE_INDIRECT_BUFFER_BIT|
                VK_BUFFER_USAGE_TRANSFER_SRC_BIT|VK_BUFFER_USAGE_TRANSFER_DST_BIT|VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT;
        VK(vkCreateBuffer(device,&b,nullptr,&buffer));
        VkMemoryRequirements req{};
        vkGetBufferMemoryRequirements(device,buffer,&req);
        allocate(memory,req,VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        VK(vkBindBufferMemory(device,buffer,memory,0));
        void* p=nullptr;
        VK(vkMapMemory(device,memory,0,limit,0,&p));
        mapped=static_cast<uint8_t*>(p);
    }

    VkDeviceSize reserve(VkDeviceSize bytes) {
        constexpr VkDeviceSize align=256;
        auto start=(cursor+align-1)&~(align-1);
        require(start<=limit && bytes<=limit-start,"staging budget exceeded");
        cursor=start+bytes;
        return start;
    }

    void image(uint32_t slot,int width,int height) {
        auto& img=images[slot];
        bool sampled=slot<4,depth=slot==5;
        GLuint texture=0;
        int levels=1;
        if (sampled) {
            int active=state(GL_ACTIVE_TEXTURE);
            glActiveTexture(GL_TEXTURE0+slot);
            texture=state(GL_TEXTURE_BINDING_2D);
            glActiveTexture(active);
            require(texture!=0,"missing texture");
            GLint base=0,last=0;
            glGetTextureParameteriv(texture,GL_TEXTURE_BASE_LEVEL,&base);
            glGetTextureParameteriv(texture,GL_TEXTURE_MAX_LEVEL,&last);
            require(base==0,"nonzero base mip");
            glGetTextureLevelParameteriv(texture,0,GL_TEXTURE_WIDTH,&width);
            glGetTextureLevelParameteriv(texture,0,GL_TEXTURE_HEIGHT,&height);
            for (int longest=std::max(width,height);longest>1 && levels<=last;longest/=2) {
                GLint size=0;
                glGetTextureLevelParameteriv(texture,levels,GL_TEXTURE_WIDTH,&size);
                if (size<=0) break;
                ++levels;
            }
        }
        require(width>0 && height>0 && width<=8192 && height<=8192,"image extent");
        img.width=width;
        img.height=height;
        img.aspect=depth ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
        if (depth) {
            GLenum point=state(GL_DRAW_FRAMEBUFFER_BINDING)==0 ? GL_DEPTH : GL_DEPTH_ATTACHMENT;
            glGetFramebufferAttachmentParameteriv(GL_DRAW_FRAMEBUFFER,point,GL_FRAMEBUFFER_ATTACHMENT_DEPTH_SIZE,&depthBits);
            require(depthBits==24 || depthBits==32,"unsupported depth");
        }
        img.format=depth ? (depthBits==24 ? VK_FORMAT_X8_D24_UNORM_PACK32 : VK_FORMAT_D32_SFLOAT)
                         : VK_FORMAT_R8G8B8A8_UNORM;
        VkImageCreateInfo info{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
        info.imageType=VK_IMAGE_TYPE_2D;
        info.format=img.format;
        info.extent={img.width,img.height,1};
        info.mipLevels=levels;
        info.arrayLayers=1;
        info.samples=VK_SAMPLE_COUNT_1_BIT;
        info.usage=VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_TRANSFER_SRC_BIT|
                (sampled ? VK_IMAGE_USAGE_SAMPLED_BIT : depth ? VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT :
                 VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT);
        VkImageFormatProperties supported{};
        if (depth && depthBits==24 && vkGetPhysicalDeviceImageFormatProperties(gpu,img.format,info.imageType,
                info.tiling,info.usage,0,&supported)!=VK_SUCCESS) {
            // RADV may expose only floating-point 32-bit depth. Compare at the
            // precision of BTA's attachment, without changing the displayed frame.
            info.format=img.format=VK_FORMAT_D32_SFLOAT;
        }
        VK(vkGetPhysicalDeviceImageFormatProperties(gpu,img.format,info.imageType,info.tiling,info.usage,0,&supported));
        require(img.width<=supported.maxExtent.width && img.height<=supported.maxExtent.height &&
                info.mipLevels<=supported.maxMipLevels,"unsupported image");
        VK(vkCreateImage(device,&info,nullptr,&img.handle));
        VkMemoryRequirements req{};
        vkGetImageMemoryRequirements(device,img.handle,&req);
        allocate(img.memory,req,VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        VK(vkBindImageMemory(device,img.handle,img.memory,0));
        VkImageViewCreateInfo v{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
        v.image=img.handle;
        v.viewType=VK_IMAGE_VIEW_TYPE_2D;
        v.format=img.format;
        v.subresourceRange={img.aspect,0,info.mipLevels,0,1};
        VK(vkCreateImageView(device,&v,nullptr,&img.view));
        for (int level=0;level<levels;level++) {
            VkBufferImageCopy copy{};
            copy.imageSubresource={img.aspect,uint32_t(level),0,1};
            copy.imageExtent={std::max(1u,img.width>>level),std::max(1u,img.height>>level),1};
            int bytes=4*copy.imageExtent.width*copy.imageExtent.height;
            copy.bufferOffset=reserve(bytes);
            auto out=mapped+copy.bufferOffset;
            if (sampled) glGetTextureImage(texture,level,GL_RGBA,GL_UNSIGNED_BYTE,bytes,out);
            else if (depth && depthBits==24) {
                glReadnPixels(0,0,width,height,GL_DEPTH_COMPONENT,GL_UNSIGNED_INT,bytes,out);
                for (int p=0;p<bytes;p+=4) {
                    uint32_t d;
                    std::memcpy(&d,out+p,4);
                    d>>=8;
                    if (img.format==VK_FORMAT_D32_SFLOAT) {
                        float z=d/16777215.0f;
                        std::memcpy(out+p,&z,4);
                    } else std::memcpy(out+p,&d,4);
                }
            } else glReadnPixels(0,0,width,height,depth ? GL_DEPTH_COMPONENT : GL_RGBA,
                    depth ? GL_FLOAT : GL_UNSIGNED_BYTE,bytes,out);
            img.copies.push_back(copy);
        }
        if (!sampled) return;
        GLint min=0,mag=0;
        glGetTextureParameteriv(texture,GL_TEXTURE_MIN_FILTER,&min);
        glGetTextureParameteriv(texture,GL_TEXTURE_MAG_FILTER,&mag);
        VkSamplerCreateInfo s{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
        s.magFilter=mag==GL_LINEAR ? VK_FILTER_LINEAR : VK_FILTER_NEAREST;
        s.minFilter=min==GL_LINEAR || min==GL_LINEAR_MIPMAP_NEAREST || min==GL_LINEAR_MIPMAP_LINEAR ?
                VK_FILTER_LINEAR : VK_FILTER_NEAREST;
        s.mipmapMode=min==GL_NEAREST_MIPMAP_LINEAR || min==GL_LINEAR_MIPMAP_LINEAR ?
                VK_SAMPLER_MIPMAP_MODE_LINEAR : VK_SAMPLER_MIPMAP_MODE_NEAREST;
        s.maxLod=min==GL_NEAREST || min==GL_LINEAR ? 0.0f : levels-1.0f;
        VK(vkCreateSampler(device,&s,nullptr,&img.sampler));
    }

    void bindings(GLuint program,GLuint arena) {
        VkDescriptorSetLayoutBinding bindings[8]{};
        VkWriteDescriptorSet update[8]{};
        VkDescriptorImageInfo textures[4]{};
        VkDescriptorBufferInfo buffers[4]{};
        for (uint32_t i=0;i<8;i++) {
            auto type=i<4 ? VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER :
                    i==7 ? VK_DESCRIPTOR_TYPE_STORAGE_BUFFER : VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
            bindings[i]={i,type,1,VK_SHADER_STAGE_VERTEX_BIT|VK_SHADER_STAGE_FRAGMENT_BIT,nullptr};
            auto& d=update[i];
            d.sType=VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
            d.dstBinding=i;
            d.descriptorType=type;
            d.descriptorCount=1;
            if (i<4) {
                textures[i]={images[i].sampler,images[i].view,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
                d.pImageInfo=&textures[i];
            } else {
                VkDeviceSize bytes=i==7 ? 64u<<20 : i==5 ? 32 : 256;
                auto offset=reserve(bytes);
                auto out=mapped+offset;
                buffers[i-4]={buffer,offset,bytes};
                d.pBufferInfo=&buffers[i-4];
                if (i==7) {
                    glGetNamedBufferSubData(arena,0,bytes,out);
                } else if (i<6) {
                    GLuint block=glGetUniformBlockIndex(program,i==4?"Matrices":"FogState");
                    require(block!=GL_INVALID_INDEX,"uniform block");
                    GLint binding=0,id=0;
                    GLint64 start=0;
                    glGetActiveUniformBlockiv(program,block,GL_UNIFORM_BLOCK_BINDING,&binding);
                    glGetIntegeri_v(GL_UNIFORM_BUFFER_BINDING,binding,&id);
                    glGetInteger64i_v(GL_UNIFORM_BUFFER_START,binding,&start);
                    require(id!=0,"missing UBO");
                    glGetNamedBufferSubData(id,start,bytes,out);
                } else {
                    std::memset(out,0,bytes);
                    auto field=[&](const char* name,int pos) {
                        GLint location=glGetUniformLocation(program,name);
                        if (location>=0) glGetnUniformfv(program,location,bytes-pos,reinterpret_cast<float*>(out+pos));
                    };
                    field("model",0); field("normalTransform",64); field("lightModelAmbient",128);
                    field("lightSourcePosition1",144); field("lightSourcePosition2",160);
                    field("lightSourceDiffuse1",176); field("uColor",192); field("uViewPortSize",208);
                    field("uLightMapStrength",216); field("uAlphaTest",220);
                }
            }
        }
        VkDescriptorSetLayoutCreateInfo ds{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
        ds.bindingCount=8;
        ds.pBindings=bindings;
        VK(vkCreateDescriptorSetLayout(device,&ds,nullptr,&setLayout));
        VkDescriptorPoolSize sizes[]={{VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER,4},
                {VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER,3},{VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,1}};
        VkDescriptorPoolCreateInfo dp{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
        dp.maxSets=1;
        dp.poolSizeCount=3;
        dp.pPoolSizes=sizes;
        VK(vkCreateDescriptorPool(device,&dp,nullptr,&descriptors));
        VkDescriptorSetAllocateInfo allocate{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
        allocate.descriptorPool=descriptors;
        allocate.descriptorSetCount=1;
        allocate.pSetLayouts=&setLayout;
        VK(vkAllocateDescriptorSets(device,&allocate,&set));
        for (auto& write:update) write.dstSet=set;
        vkUpdateDescriptorSets(device,8,update,0,nullptr);
        VkPipelineLayoutCreateInfo pi{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        pi.setLayoutCount=1;
        pi.pSetLayouts=&setLayout;
        VK(vkCreatePipelineLayout(device,&pi,nullptr,&layout));
    }

    void graphics(const std::string& vs,const std::string& fs,uint32_t width,uint32_t height) {
        shaderc::Compiler compiler;
        shaderc::CompileOptions options;
        options.SetTargetEnvironment(shaderc_target_env_vulkan,shaderc_env_version_vulkan_1_3);
        options.SetAutoMapLocations(true);
        VkPipelineShaderStageCreateInfo stages[2]{};
        for (int i=0;i<2;i++) {
            auto result=compiler.CompileGlslToSpv(i ? fs : vs,i ? shaderc_fragment_shader : shaderc_vertex_shader,
                    "terrain","main",options);
            if (result.GetCompilationStatus()!=shaderc_compilation_status_success)
                throw std::runtime_error(result.GetErrorMessage());
            VkShaderModuleCreateInfo module{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
            module.codeSize=(result.cend()-result.cbegin())*4;
            module.pCode=result.cbegin();
            VK(vkCreateShaderModule(device,&module,nullptr,&shaders[i]));
            stages[i].sType=VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO;
            stages[i].stage=i ? VK_SHADER_STAGE_FRAGMENT_BIT : VK_SHADER_STAGE_VERTEX_BIT;
            stages[i].module=shaders[i];
            stages[i].pName="main";
        }
        VkPipelineRenderingCreateInfo attachments{VK_STRUCTURE_TYPE_PIPELINE_RENDERING_CREATE_INFO};
        attachments.colorAttachmentCount=1;
        attachments.pColorAttachmentFormats=&images[4].format;
        attachments.depthAttachmentFormat=images[5].format;
        VkGraphicsPipelineCreateInfo p{VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO,&attachments};
        p.stageCount=2;
        p.pStages=stages;
        p.layout=layout;
        VkPipelineVertexInputStateCreateInfo input{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
        VkPipelineInputAssemblyStateCreateInfo assembly{VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO};
        assembly.topology=VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
        VkViewport viewport{0,0,float(width),float(height),0,1};
        VkRect2D scissor{{0,0},{width,height}};
        VkPipelineViewportDepthClipControlCreateInfoEXT clip{VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_DEPTH_CLIP_CONTROL_CREATE_INFO_EXT};
        clip.negativeOneToOne=VK_TRUE;
        VkPipelineViewportStateCreateInfo view{VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO,&clip};
        view.viewportCount=view.scissorCount=1;
        view.pViewports=&viewport;
        view.pScissors=&scissor;
        VkPipelineRasterizationStateCreateInfo raster{VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO};
        raster.lineWidth=1;
        raster.frontFace=state(GL_FRONT_FACE)==GL_CCW ? VK_FRONT_FACE_CLOCKWISE : VK_FRONT_FACE_COUNTER_CLOCKWISE;
        raster.cullMode=glIsEnabled(GL_CULL_FACE) ? (state(GL_CULL_FACE_MODE)==GL_BACK ?
                VK_CULL_MODE_BACK_BIT : VK_CULL_MODE_FRONT_BIT) : VK_CULL_MODE_NONE;
        VkPipelineMultisampleStateCreateInfo ms{VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO};
        ms.rasterizationSamples=VK_SAMPLE_COUNT_1_BIT;
        VkPipelineDepthStencilStateCreateInfo ds{VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO};
        ds.depthTestEnable=ds.depthWriteEnable=VK_TRUE;
        require(state(GL_DEPTH_FUNC)==GL_LESS || state(GL_DEPTH_FUNC)==GL_LEQUAL,"depth function");
        ds.depthCompareOp=state(GL_DEPTH_FUNC)==GL_LESS ? VK_COMPARE_OP_LESS : VK_COMPARE_OP_LESS_OR_EQUAL;
        VkPipelineColorBlendAttachmentState color{};
        color.colorWriteMask=15;
        VkPipelineColorBlendStateCreateInfo blend{VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO};
        blend.attachmentCount=1;
        blend.pAttachments=&color;
        p.pVertexInputState=&input;
        p.pInputAssemblyState=&assembly;
        p.pViewportState=&view;
        p.pRasterizationState=&raster;
        p.pMultisampleState=&ms;
        p.pDepthStencilState=&ds;
        p.pColorBlendState=&blend;
        VK(vkCreateGraphicsPipelines(device,VK_NULL_HANDLE,1,&p,nullptr,&pipeline));
    }

    void transition(Image& img,VkImageLayout from,VkImageLayout to) {
        VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
        b.oldLayout=from;
        b.newLayout=to;
        b.srcAccessMask=from==VK_IMAGE_LAYOUT_UNDEFINED ? 0 : VK_ACCESS_MEMORY_WRITE_BIT;
        b.dstAccessMask=VK_ACCESS_MEMORY_READ_BIT|VK_ACCESS_MEMORY_WRITE_BIT;
        b.srcQueueFamilyIndex=b.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        b.image=img.handle;
        b.subresourceRange={img.aspect,0,uint32_t(img.copies.size()),0,1};
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                0,0,nullptr,0,nullptr,1,&b);
    }

    void draw(GLuint indirect,uint32_t n,uint32_t width,uint32_t height,uint8_t* output) {
        require(n>0 && n<=properties.limits.maxDrawIndirectCount,"draw count");
        auto offset=reserve(n*16);
        glGetNamedBufferSubData(indirect,0,n*16,mapped+offset);
        VkCommandPoolCreateInfo cp{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        cp.queueFamilyIndex=family;
        VK(vkCreateCommandPool(device,&cp,nullptr,&pool));
        VkCommandBufferAllocateInfo a{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        a.commandPool=pool;
        a.commandBufferCount=1;
        VK(vkAllocateCommandBuffers(device,&a,&cmd));
        VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        begin.flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        VK(vkBeginCommandBuffer(cmd,&begin));
        VkRenderingAttachmentInfo attachment[2]{};
        for (int i=0;i<6;i++) {
            auto& img=images[i];
            transition(img,VK_IMAGE_LAYOUT_UNDEFINED,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdCopyBufferToImage(cmd,buffer,img.handle,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,img.copies.size(),img.copies.data());
            auto layout=i<4 ? VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL :
                    i==4 ? VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL : VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
            transition(img,VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,layout);
            if (i>=4) {
                auto& target=attachment[i-4];
                target.sType=VK_STRUCTURE_TYPE_RENDERING_ATTACHMENT_INFO;
                target.imageView=img.view;
                target.imageLayout=layout;
                target.loadOp=VK_ATTACHMENT_LOAD_OP_LOAD;
                target.storeOp=VK_ATTACHMENT_STORE_OP_STORE;
            }
        }
        VkRenderingInfo info{VK_STRUCTURE_TYPE_RENDERING_INFO};
        info.renderArea={{0,0},{width,height}};
        info.layerCount=1;
        info.colorAttachmentCount=1;
        info.pColorAttachments=&attachment[0];
        info.pDepthAttachment=&attachment[1];
        vkCmdBeginRendering(cmd,&info);
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,pipeline);
        vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,layout,0,1,&set,0,nullptr);
        vkCmdDrawIndirect(cmd,buffer,offset,n,16);
        vkCmdEndRendering(cmd);
        auto bytes=4*width*height;
        auto target=reserve(2*bytes);
        for (int i=0;i<2;i++) {
            auto& img=images[4+i];
            transition(img,attachment[i].imageLayout,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
            auto copy=img.copies[0];
            copy.bufferOffset=target+i*bytes;
            vkCmdCopyImageToBuffer(cmd,img.handle,VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL,buffer,1,&copy);
        }
        VkMemoryBarrier host{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
        host.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
        host.dstAccessMask=VK_ACCESS_HOST_READ_BIT;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_HOST_BIT,0,1,&host,0,nullptr,0,nullptr);
        VK(vkEndCommandBuffer(cmd));
        VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        submit.commandBufferCount=1;
        submit.pCommandBuffers=&cmd;
        VK(vkQueueSubmit(queue,1,&submit,VK_NULL_HANDLE));
        submitted=true;
        VK(vkQueueWaitIdle(queue));
        submitted=false;
        uint32_t written=0;
        for (uint32_t i=0;i<bytes;i+=4)
            if (std::memcmp(mapped+target+i,mapped+images[4].copies[0].bufferOffset+i,4)!=0) written++;
        std::memcpy(output,mapped+target,2*bytes);
        if (depthBits==24 && images[5].format==VK_FORMAT_D32_SFLOAT) {
            for (uint32_t i=0;i<bytes;i+=4) {
                float z;
                std::memcpy(&z,output+bytes+i,4);
                require(z>=0 && z<=1,"invalid depth");
                uint32_t v=uint32_t(std::round(double(z)*16777215.0));
                std::memcpy(output+bytes+i,&v,4);
            }
        }
        std::fprintf(stderr,"VULKAN_NATIVE device=%s draws=%u changed=%u depth_bits=%d format=%d staged=%llu\n",
                properties.deviceName,n,written,depthBits,images[5].format,static_cast<unsigned long long>(cursor));
    }
};
} // namespace

extern "C" JNIEXPORT jboolean JNICALL Java_dev_kxnar_bta_mesh_VulkanReplay_render(
        JNIEnv* env,jclass,jstring vs,jstring fs,jint program,jint arena,jint commands,jint n,
        jint width,jint height,jobject result) {
    try {
        require(width>0 && width<=4096 && height>0 && height<=4096 && n>0 && n<=16384,"extent");
        auto output=static_cast<uint8_t*>(env->GetDirectBufferAddress(result));
        require(output && env->GetDirectBufferCapacity(result)==8LL*width*height,"output size");
        Replay replay;
        replay.select();
        replay.stage();
        for (int i=0;i<6;i++) replay.image(i,width,height);
        replay.bindings(program,arena);
        replay.graphics(text(env,vs),text(env,fs),width,height);
        replay.draw(commands,n,width,height,output);
        return JNI_TRUE;
    } catch (const std::exception& error) {
        std::fprintf(stderr,"VULKAN_NATIVE unavailable: %s\n",error.what());
        return JNI_FALSE;
    }
}
