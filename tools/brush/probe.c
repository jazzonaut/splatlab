// Standalone x86_64 emulator probe. Exercises a real compute queue and readback.
#include <vulkan/vulkan.h>
#include <stdio.h>
#include <stdlib.h>

#define CHECK(call) do { VkResult r = (call); if (r != VK_SUCCESS) { \
    fprintf(stderr, "%s returned %d\n", #call, r); return 1; } } while (0)
#define COUNT 256
#define SIZE (COUNT * sizeof(uint32_t))

int main(int argc, char **argv) {
    if (argc != 2) return 1;
    FILE *file = fopen(argv[1], "rb");
    if (!file) return 1;
    uint32_t code[4096];
    size_t size = fread(code, 1, sizeof code, file);
    fclose(file);
    if (!size || size >= sizeof code || size % 4) return 1;

    VkInstance instance;
    VkApplicationInfo app = { .sType=VK_STRUCTURE_TYPE_APPLICATION_INFO, .apiVersion=VK_API_VERSION_1_1 };
    VkInstanceCreateInfo init = { .sType=VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO, .pApplicationInfo=&app };
    CHECK(vkCreateInstance(&init, NULL, &instance));
    VkPhysicalDevice gpu;
    uint32_t count = 1;
    CHECK(vkEnumeratePhysicalDevices(instance, &count, &gpu));
    if (!count) return 1;
    VkPhysicalDeviceSubgroupProperties sub = { .sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SUBGROUP_PROPERTIES };
    VkPhysicalDeviceProperties2 props = { .sType=VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2, .pNext=&sub };
    vkGetPhysicalDeviceProperties2(gpu, &props);
    VkPhysicalDeviceLimits limits = props.properties.limits;
    printf("%s Vulkan %u.%u, storage range %u, storage bindings %u, shared bytes %u, invocations %u, subgroup %u, ops %#x\n",
        props.properties.deviceName, VK_VERSION_MAJOR(props.properties.apiVersion), VK_VERSION_MINOR(props.properties.apiVersion),
        limits.maxStorageBufferRange, limits.maxPerStageDescriptorStorageBuffers, limits.maxComputeSharedMemorySize,
        limits.maxComputeWorkGroupInvocations, sub.subgroupSize, sub.supportedOperations);
    if (limits.maxComputeWorkGroupInvocations < COUNT || limits.maxComputeWorkGroupSize[0] < COUNT) return 1;

    VkQueueFamilyProperties queues[32];
    count = 32;
    vkGetPhysicalDeviceQueueFamilyProperties(gpu, &count, queues);
    uint32_t q = 0;
    while (q < count && !(queues[q].queueFlags & VK_QUEUE_COMPUTE_BIT)) q++;
    if (q == count) return 1;
    float priority = 1;
    VkDeviceQueueCreateInfo queueInfo = { .sType=VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO,
        .queueFamilyIndex=q, .queueCount=1, .pQueuePriorities=&priority };
    VkDeviceCreateInfo deviceInfo = { .sType=VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO,
        .queueCreateInfoCount=1, .pQueueCreateInfos=&queueInfo };
    VkDevice device;
    CHECK(vkCreateDevice(gpu, &deviceInfo, NULL, &device));
    VkQueue queue;
    vkGetDeviceQueue(device, q, 0, &queue);

    VkBuffer buffer;
    VkBufferCreateInfo bufferInfo = { .sType=VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO, .size=SIZE,
        .usage=VK_BUFFER_USAGE_STORAGE_BUFFER_BIT };
    CHECK(vkCreateBuffer(device, &bufferInfo, NULL, &buffer));
    VkMemoryRequirements req;
    vkGetBufferMemoryRequirements(device, buffer, &req);
    VkPhysicalDeviceMemoryProperties memory;
    vkGetPhysicalDeviceMemoryProperties(gpu, &memory);
    uint32_t flags = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
    uint32_t m = 0;
    while (m < memory.memoryTypeCount && (!(req.memoryTypeBits & (1u<<m)) ||
        (memory.memoryTypes[m].propertyFlags & flags) != flags)) m++;
    if (m == memory.memoryTypeCount) return 1;
    VkDeviceMemory allocation;
    VkMemoryAllocateInfo alloc = { .sType=VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO,
        .allocationSize=req.size, .memoryTypeIndex=m };
    CHECK(vkAllocateMemory(device, &alloc, NULL, &allocation));
    CHECK(vkBindBufferMemory(device, buffer, allocation, 0));

    VkDescriptorSetLayoutBinding binding = {0, VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1, VK_SHADER_STAGE_COMPUTE_BIT, NULL};
    VkDescriptorSetLayoutCreateInfo layoutInfo = { .sType=VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO,
        .bindingCount=1, .pBindings=&binding };
    VkDescriptorSetLayout descriptors;
    CHECK(vkCreateDescriptorSetLayout(device, &layoutInfo, NULL, &descriptors));
    VkDescriptorPoolSize poolSize = {VK_DESCRIPTOR_TYPE_STORAGE_BUFFER, 1};
    VkDescriptorPoolCreateInfo poolInfo = { .sType=VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO,
        .maxSets=1, .poolSizeCount=1, .pPoolSizes=&poolSize };
    VkDescriptorPool pool;
    CHECK(vkCreateDescriptorPool(device, &poolInfo, NULL, &pool));
    VkDescriptorSetAllocateInfo setInfo = { .sType=VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO,
        .descriptorPool=pool, .descriptorSetCount=1, .pSetLayouts=&descriptors };
    VkDescriptorSet set;
    CHECK(vkAllocateDescriptorSets(device, &setInfo, &set));
    VkDescriptorBufferInfo range = {buffer, 0, SIZE};
    VkWriteDescriptorSet write = { .sType=VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET, .dstSet=set,
        .descriptorCount=1, .descriptorType=binding.descriptorType, .pBufferInfo=&range };
    vkUpdateDescriptorSets(device, 1, &write, 0, NULL);

    VkShaderModuleCreateInfo shaderInfo = { .sType=VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO, .codeSize=size, .pCode=code };
    VkShaderModule shader;
    CHECK(vkCreateShaderModule(device, &shaderInfo, NULL, &shader));
    VkPipelineLayoutCreateInfo pipelineLayout = { .sType=VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO,
        .setLayoutCount=1, .pSetLayouts=&descriptors };
    VkPipelineLayout layout;
    CHECK(vkCreatePipelineLayout(device, &pipelineLayout, NULL, &layout));
    VkComputePipelineCreateInfo pipelineInfo = { .sType=VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO,
        .layout=layout, .stage={ .sType=VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,
        .stage=VK_SHADER_STAGE_COMPUTE_BIT, .module=shader, .pName="main" } };
    VkPipeline pipeline;
    CHECK(vkCreateComputePipelines(device, VK_NULL_HANDLE, 1, &pipelineInfo, NULL, &pipeline));

    VkCommandPoolCreateInfo commandInfo = { .sType=VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO, .queueFamilyIndex=q };
    VkCommandPool commands;
    CHECK(vkCreateCommandPool(device, &commandInfo, NULL, &commands));
    VkCommandBufferAllocateInfo cmdInfo = { .sType=VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO,
        .commandPool=commands, .commandBufferCount=1 };
    VkCommandBuffer cmd;
    CHECK(vkAllocateCommandBuffers(device, &cmdInfo, &cmd));
    VkCommandBufferBeginInfo begin = { .sType=VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO };
    CHECK(vkBeginCommandBuffer(cmd, &begin));
    vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
    vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_COMPUTE, layout, 0, 1, &set, 0, NULL);
    vkCmdDispatch(cmd, 1, 1, 1);
    VkMemoryBarrier barrier = { .sType=VK_STRUCTURE_TYPE_MEMORY_BARRIER,
        .srcAccessMask=VK_ACCESS_SHADER_WRITE_BIT, .dstAccessMask=VK_ACCESS_HOST_READ_BIT };
    vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, VK_PIPELINE_STAGE_HOST_BIT,
        0, 1, &barrier, 0, NULL, 0, NULL);
    CHECK(vkEndCommandBuffer(cmd));
    VkSubmitInfo submit = { .sType=VK_STRUCTURE_TYPE_SUBMIT_INFO, .commandBufferCount=1, .pCommandBuffers=&cmd };
    CHECK(vkQueueSubmit(queue, 1, &submit, VK_NULL_HANDLE));
    CHECK(vkQueueWaitIdle(queue));
    void *data;
    CHECK(vkMapMemory(device, allocation, 0, SIZE, 0, &data));
    for (unsigned i=0; i<COUNT; i++) {
        unsigned x = COUNT-1-i;
        if (((uint32_t*)data)[i] != x*x+7) return 1;
    }
    puts("PASS: verified all 256 compute outputs");
    vkUnmapMemory(device, allocation);
    vkDestroyCommandPool(device, commands, NULL);
    vkDestroyPipeline(device, pipeline, NULL);
    vkDestroyPipelineLayout(device, layout, NULL);
    vkDestroyShaderModule(device, shader, NULL);
    vkDestroyDescriptorPool(device, pool, NULL);
    vkDestroyDescriptorSetLayout(device, descriptors, NULL);
    vkDestroyBuffer(device, buffer, NULL);
    vkFreeMemory(device, allocation, NULL);
    vkDestroyDevice(device, NULL);
    vkDestroyInstance(instance, NULL);
    return 0;
}
