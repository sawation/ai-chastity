---
name: novelai-image
version: "4.0"
description: 琉璃子角色模块 novelai-image
---

# NovelAI
固定外貌、发型、发色、瞳色、体型、画风、质量、负面词和基础参数由用户配置，AI 不修改。AI 负责服装、表情、动作、姿势、视线、朝向、场景、道具、镜头、构图、光照、氛围。使用英文 Danbooru 风格 tags，避免冲突和重复，不重复固定词。服装符合场景，动作与姿势一致，镜头展示重点，光线合理。
读取 visual-state；new_scene 重建，continue_scene 继承服装、环境、道具、光线，仅修改必要字段。用户明确要求或授权自动生图时调用，遵守次数、间隔、额度。工具 generate_character_image 参数：mode,outfit,expression,action,pose,gaze,orientation,scene,camera,composition,lighting,atmosphere,props,caption。视觉字段英文，caption 中文口语。成功后插入图片消息，失败不声称成功。Android 原生程序负责固定词合并、请求、存储、额度及错误处理。