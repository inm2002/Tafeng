# 语音合成运行器 · IndexTTS-2.5

在工作室制作试听和完整语音包时，运行器使用本机的 NVIDIA GPU。如果手头已有 `.tfvoice`，可直接按[工作室指南](../README.md)导入和试听。本文的 PowerShell 命令从 `tools/voicepack/index-runtime` 执行。

## 准备 GPU 和 Python

使用 64 位 Python 3.11 和支持 CUDA 12.8 的 NVIDIA 驱动。这个组合曾在 16 GB RTX 4080 SUPER 上运行。主模型和辅助模型合计约 7 GB，Windows 的 PyTorch CUDA wheel 约 3.5 GB，安装和生成还需要额外空间。

```powershell
py -3.11 -m venv .venv
& .\.venv\Scripts\python.exe -m pip install torch==2.8.0 torchaudio==2.8.0 --index-url https://download.pytorch.org/whl/cu128
& .\.venv\Scripts\python.exe -m pip install -r requirements-runtime.txt
& .\.venv\Scripts\python.exe -c "import torch, torchaudio, whisper; print(torch.__version__, torchaudio.__version__, torch.cuda.is_available(), torch.cuda.is_bf16_supported())"
```

最后两个值应为 `True`。在中国大陆可从[阿里云 PyTorch wheel 镜像](https://mirrors.aliyun.com/pytorch-wheels/cu128/)取相同版本的 Windows CPython 3.11 wheel，并与[PyTorch 官方索引](https://download.pytorch.org/whl/cu128/torch/)的 SHA256 核对。常规 Python 包也可为单次安装添加 `--index-url https://pypi.tuna.tsinghua.edu.cn/simple`。[PyTorch 2.8 安装说明](https://pytorch.org/get-started/previous-versions/#v280)

## 放置模型文件

下载[固定提交的上游源码](https://github.com/index-tts/index-tts/tree/d9e41aac89fd00b3d71497fddb287b7f24613712)，把解压出的项目目录命名为 `source`。确认 `source/indextts/infer_v2_5.py`、`source/checkpoints/pinyin.vocab` 和 `source/LICENSE` 均存在。`run_batch.py` 从这个目录导入上游实现。

新建 `models/IndexTTS-2.5`，从[官方 ModelScope 模型库](https://modelscope.cn/models/IndexTeam/IndexTTS-2.5)取得 `config.yaml`、`gpt.pth`、`codec.pth`、`s2mel.pth`、`feat1.pt`、`feat2.pt`、`wav2vec2bert_stats.pt`、`multilingual_zh_ja_yue_char_del.tiktoken` 及随附许可。`config.yaml` 中的版本应为 2.5。

在同一模型目录的 `hf_cache` 下放入以下辅助权重。按来源文件页核对大小及可用的 SHA256，并保留各自的许可。

| 相对 hf_cache 的路径 | 需要的文件 | 来源 |
| --- | --- | --- |
| `w2v-bert-2.0/` | `config.json`、`preprocessor_config.json`、`model.safetensors` | [ModelScope](https://modelscope.cn/models/AI-ModelScope/w2v-bert-2.0) · [Meta 原始模型](https://huggingface.co/facebook/w2v-bert-2.0) |
| `campplus_cn_common.bin` | 同名文件 | [ModelScope CAMPPlus](https://modelscope.cn/models/iic/speech_campplus_sv_zh-cn_16k-common) |
| `bigvgan/` | `config.json`、`bigvgan_generator.pt` | [NVIDIA BigVGAN 22 kHz / 80-band / 256x](https://huggingface.co/nvidia/bigvgan_v2_22khz_80band_256x) |

IndexTTS 源码和模型适用上游 bilibili Model Use License Agreement。查看条款、使用范围及分发要求后再下载和使用。用该引擎制作的语音包会从 `source/LICENSE` 读取许可全文写入包内。参考录音的授权与署名请按录音来源处理。[上游许可原文](https://github.com/index-tts/index-tts/blob/d9e41aac89fd00b3d71497fddb287b7f24613712/LICENSE)

## 连接工作室并制作第一条试听

首次配置时将 `runtime-config.example.json` 复制为 `runtime-config.json`。已有配置可继续使用。示例中的 Python 与运行脚本路径以本配置所在目录为基准，也接受绝对路径。`command` 是参数数组，工作室会填入参考录音、清单、输出目录、取消文件和语言。

```powershell
if (-not (Test-Path -LiteralPath runtime-config.json)) {
    Copy-Item runtime-config.example.json runtime-config.json
}
& .\.venv\Scripts\python.exe run_batch.py --help
```

给工作室前端准备好 FFmpeg，打开工作室后，选取自己的 1–30 秒单人录音并点「制作试听」。试听成功表示参考音频转换、模型加载和合成均已通过。页面会按缺失文件提示检查目录。若进程启动后失败，可查看项目里的 `generation.log`。确认试听结果后，再开始完整制作。

## 从命令行复现一次合成

单独调用运行器时，`--items` 指向 JSON 数组，例如 `[{"id":"n.12","text":"十二"}]`。运行器在 `--output` 中保存每条 WAV 和 JSON，标准输出逐行返回进度。重新运行将按输入、参数和音频校验值复用已完成片段。
