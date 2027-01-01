# VoxNexus 离线翻译

## 当前方案

仅使用 VoxNexus-MT-0.6B Q4_0。模型文件大小为 362,850,848 字节。支持范围以 [语言映射](../app/src/main/bindings/hy/vox_languages.json) 为准，包括中文、英语和印尼语。语音输入、朗读、词典及图片识别资源继续独立管理。

普通 APK 默认不含权重。用户从官方页面取得模型后，在首次使用时导入。已安装的 VoxNexus 会复用。旧 Hy-MT3 权重可在语言管理中确认清理，其他语言资源保留。

## 发布

在 GitHub Actions 手动运行 Build Android App，选择 release 和 arm64-v8a。保持 bundled_vox 为 false 即生成普通包。明确需要内嵌时，将 bundled_vox 设为 true，仓库需配置具有模型访问权限的 HF_TOKEN。两个版本需要分别运行，内嵌版产物带 -bundled 后缀。使用相同提交和签名配置可保持版本一致。

## 验证

运行 `python -B tools/check_hy.py` 检查资源清单和打包约束。Actions 会检查 APK 内的 GGUF 文件数量和大小。构建仅通过 Actions 手动触发。安装后导入模型，断网验证中英印尼语双向翻译和已安装的语音、词典及图片功能。
