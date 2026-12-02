# SPW ReplayGain Calculator

一个 [Salt Player 创意工坊（SPW Workshop）](https://saltplayer.com/workshop/getting-started) 插件，用于为 Salt Player 的「**音量平衡**」功能准备数据。

Salt Player 的「音量平衡」会读取音频文件中的 ReplayGain 标签来统一不同歌曲的播放音量，但**不会自动计算**这些标签。本插件默认**内置 FFmpeg 原生库**，在插件进程内用 EBU R128 测量歌曲响度，计算 **ReplayGain 2.0** 增益并写入文件标签；也可以在配置中填写外置 `ffmpeg` 路径来改用系统已有的 FFmpeg。

- 插件 ID：`com.alierkitten.spw.replaygain`
- 构建产物：`build/libs/plugin-com.alierkitten.spw.replaygain-1.0.0.spmod`

## 与「音量平衡」的关系

1. 本插件把 `REPLAYGAIN_TRACK_GAIN`、`REPLAYGAIN_TRACK_PEAK` 等标签写入 MP3 / FLAC / OGG 文件。
2. 在 Salt Player 中开启「音量平衡」后，播放器会读取这些标签，自动拉平各歌曲的音量差异。
3. 插件使用 **SQLite** 记录已处理歌曲，避免重复计算。

参考响度可在插件配置中自定义，默认 **-18 LUFS**。

## 环境要求

- **Salt Player for Windows / Linux** 1.19+（支持 Workshop / Mod 的桌面版）。
- 插件运行在 SPW 自带 JVM 中，源码按 **JDK 25** 编译。
- 默认**无需安装 FFmpeg**：FFmpeg 原生库已随 `.spmod` 一起分发，在插件进程内完成解码与测量。
- 可选外置 FFmpeg：在插件设置中填写可执行文件或其所在目录的绝对路径后，改为调用该程序；留空则始终使用内置库。
- 不会自动读取 `PATH` 或 `FFMPEG_PATH`，外置模式需要显式填写配置。
- 当前内置 **Windows x86_64** 与 **Linux x86_64** 两套原生库，插件包通用，运行时自动选择对应平台。其它架构可通过外置 FFmpeg 支持。

## 构建

```powershell
# Windows
.\gradlew.bat plugin
```

```bash
# Linux / macOS
./gradlew plugin
```

构建成功后将生成的 `.spmod` 文件导入 Salt Player，启用插件并授予曲库读取权限即可。

## 使用

- **自动索引**：开启「启动时自动补扫」后，插件启用时会自动处理尚未索引的歌曲。
- **手动索引**：配置页提供「索引全部歌曲」「重新全量索引」「索引当前播放歌曲」按钮。
- 未授予曲库权限时，索引任务会提示并跳过，不影响播放器运行。

## 配置项

| 配置项 | 类型 | 默认值 | 说明 |
| --- | --- | --- | --- |
| 参考响度 (LUFS) | 文本 | `-18.0` | 目标响度，范围 `-30.0` ~ `0.0` |
| 外置 FFmpeg 路径（可选） | 文本 | 空 | 填写可执行文件绝对路径或其所在目录；填写后优先使用外置 ffmpeg，留空使用内置库 |
| 启动时自动补扫 | 开关 | `false` | 启用后自动处理未索引曲目 |
| 将结果写入文件标签 | 开关 | `true` | 关闭后仅测量并记录到数据库，不修改音频文件 |
| 同时计算的歌曲数 | 整数 | `0`（自动） | `0` = 按 CPU 核心数自动决定；其它正值范围 `1~64`。修改后需重启插件生效 |

增益计算公式：

```text
REPLAYGAIN_TRACK_GAIN = 参考响度 - 实测集成响度
```

## 目录结构

```text
spw-replay-gain-calculator/
├── build.gradle.kts                 # Kotlin/JDK 25、内置 FFmpeg 依赖、spmod 元数据与权限
├── settings.gradle.kts              # JitPack、workshop 插件解析
├── gradle/libs.versions.toml        # 版本目录
├── gradle/wrapper/                  # Gradle Wrapper
├── gradlew / gradlew.bat
└── src/main/
    ├── kotlin/com/alierkitten/spw/replaygain/
    │   ├── MainPlugin.kt            # 插件入口、生命周期、自动补扫
    │   ├── config/PluginConfig.kt   # 配置读取与数据目录
    │   ├── util/FfmpegChecker.kt    # 可选外置 FFmpeg 路径校验
    │   ├── replaygain/
    │   │   ├── ReplayGainEngine.kt  # 内置 FFmpeg 进程内 ebur128 测量与增益计算
    │   │   ├── ReplayGainResult.kt  # 测量结果
    │   │   └── TagWriter.kt         # MP3/FLAC/OGG 标签写入
    │   └── index/
    │       ├── IndexStore.kt        # SQLite 持久化
    │       └── IndexService.kt      # 索引流水线
    └── resources/
        └── preference_config.json   # 配置界面
```

## 数据库

SQLite 文件位置：

```text
workshop/data/com.alierkitten.spw.replaygain/replaygain.db
```

表结构：

```sql
CREATE TABLE indexed_tracks (
    track_key TEXT PRIMARY KEY,   -- 歌曲 ID，缺失时使用文件路径
    track_id TEXT,
    path TEXT NOT NULL,
    album TEXT,
    integrated_loudness REAL,
    true_peak_db REAL,
    track_gain REAL,
    track_peak REAL,
    reference REAL,
    status TEXT,
    indexed_at INTEGER
);
```

## 权限

| 权限 | 用途 |
| --- | --- |
| `library-read` | 读取曲库歌曲元数据与文件路径 |

未授予 `library-read` 时，索引任务会提示并跳过。

## 限制

- 支持 **MP3 / FLAC / OGG**，暂不支持 M4A / MP4。
- 内置 FFmpeg 目前仅覆盖 **Windows / Linux x86_64**；其它架构需自行提供外置 FFmpeg 并在配置中填写其绝对路径。
- 新导入的歌曲会在下次启用插件或手动点击按钮时被处理。
- 内置 FFmpeg 原生库遵循 FFmpeg/JavaCV 对应的开源许可证（GPL）。
