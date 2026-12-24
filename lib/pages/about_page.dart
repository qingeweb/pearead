// Mobile settings use the same restrained shell in both presentations.
// Windows retains its embedded archive/classic layout and all actions share
// the existing handlers.
import 'dart:async';

import 'package:cupertino_ui/cupertino_ui.dart';
import 'package:material_ui/material_ui.dart';
import 'package:flutter/services.dart';
import 'package:flutter_lucide/flutter_lucide.dart';
import 'package:url_launcher/url_launcher.dart';

import '../services/app_build_info.dart';
import '../services/desktop_platform.dart' show isWindowsDesktop;
import '../services/lanzou_download_service.dart';
import '../services/lanzou_update_checker.dart';
import '../widgets/app_ui/app_ui_scope.dart';
import '../widgets/home/home_design.dart';
import '../widgets/settings/classic_settings_icons.dart';
import '../widgets/settings/settings_adaptive.dart';
import '../widgets/settings/settings_archive_page.dart';
import '../widgets/settings/settings_presentation.dart';
import '../widgets/settings/settings_widgets.dart';
import '../widgets/wenku/wenku_ui.dart';

/// About page in the selected presentation: centered logo/name header, a short
/// intro paragraph, then the version / updates / licences / source / feedback
/// rows and the support card.
class AboutPage extends StatelessWidget {
  const AboutPage({super.key});

  static const versionText = AppBuildInfo.version;

  /// Bundled WeChat reward code (赞赏码), shown large in a dialog from the
  /// support card. v208 replaces the upstream image with the user-provided
  /// reward code while keeping the same asset path.
  static const _wechatRewardAsset = 'assets/images/wechat_reward.png';

  /// Pixel width of the bundled logo (assets/images/app_logo.png). The
  /// user-provided 砀山酥梨 icon is 500px wide; clamping to the real asset
  /// width keeps a high-DPI device from asking the decoder to upscale.
  static const _logoPixelWidth = 500;

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final palette = HomePalette.of(context);
    final scheme = theme.colorScheme;
    final classic = AppUiScope.isClassic(context);
    final mobile = !isWindowsDesktop;

    final content = ListView(
      key: const ValueKey('about-scroll'),
      padding: mobile
          ? EdgeInsets.fromLTRB(
              16 + MediaQuery.paddingOf(context).left,
              12,
              16 + MediaQuery.paddingOf(context).right,
              24 + MediaQuery.paddingOf(context).bottom,
            )
          : featurePadding(context),
      children: [
        const _AboutLogo(),
        const SizedBox(height: 12),
        const _AboutHeading(),
        const SizedBox(height: 16),
        Text(
          '梨子阅读把小说、短剧、漫剧、漫画和听书聚到一起。'
          '所有签名与解密都在你的手机本地完成，不依赖第三方服务。',
          style: theme.textTheme.bodyMedium?.copyWith(
            color: mobile ? palette.muted : scheme.onSurfaceVariant,
            height: 1.7,
          ),
        ),
        const SizedBox(height: 12),
        // The archive page labels its info panel; the pre-#291 page put the
        // grouped card straight under the intro paragraph.
        if (!mobile && !classic) ...[
          const SizedBox(height: 12),
          const SettingsSection(title: '应用信息', code: 'PEAREAD / ABOUT'),
          const SizedBox(height: 14),
        ],
        const _AboutInfoCard(),
        const SizedBox(height: 20),
        const _SupportCard(),
        const SizedBox(height: 24),
        Center(
          child: Text(
            '仅限个人学习研究使用\n请遵守相关法律法规',
            textAlign: TextAlign.center,
            style: TextStyle(fontSize: 12, color: palette.muted, height: 1.5),
          ),
        ),
        const SizedBox(height: 8),
      ],
    );
    if (mobile) {
      final page = SettingsPresentation(
        child: SettingsScaffold(
          title: '关于',
          showBack: Navigator.of(context).canPop(),
          body: content,
        ),
      );
      return classic ? page : WenkuScope(entrance: false, child: page);
    }
    return SettingsArchivePage(
      title: '关于',
      code: 'SYSTEM / ABOUT',
      child: content,
    );
  }

  /// 版本行点按：把版本号写进剪贴板，并用 SnackBar 明示已复制。
  static void _copyVersion(BuildContext context) {
    unawaited(Clipboard.setData(ClipboardData(text: AppBuildInfo.label)));
    ScaffoldMessenger.of(
      context,
    ).showSnackBar(const SnackBar(content: Text('已复制版本号')));
  }

  /// 微信赞赏码弹窗：大图 + 一句扫码提示，点遮罩或「关闭」退出。
  static Future<void> _showWechatReward(BuildContext context) {
    final palette = HomePalette.of(context);
    return showDialog<void>(
      context: context,
      builder: (context) => Dialog(
        shape: RoundedRectangleBorder(borderRadius: BorderRadius.circular(16)),
        child: Padding(
          padding: const EdgeInsets.fromLTRB(20, 20, 20, 8),
          child: Column(
            mainAxisSize: MainAxisSize.min,
            children: [
              ClipRRect(
                borderRadius: BorderRadius.circular(8),
                child: Image.asset(
                  _wechatRewardAsset,
                  width: 240,
                  height: 240,
                  fit: BoxFit.contain,
                ),
              ),
              const SizedBox(height: 12),
              Text(
                '微信扫一扫，赞赏作者',
                style: TextStyle(fontSize: 14, color: palette.muted),
              ),
              Align(
                alignment: Alignment.centerRight,
                child: TextButton(
                  onPressed: () => Navigator.of(context).pop(),
                  child: const Text('关闭'),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

/// 信息卡：版本（点按复制）、检查更新、开源许可、源码与反馈。
class _AboutInfoCard extends StatelessWidget {
  const _AboutInfoCard();

  /// Fixed chrome around the version row: card gutters, the 38dp icon tile (or
  /// the 21dp archive glyph), the gaps and the trailing copy glyph/chevron.
  static const _classicChrome = 16 + 16 + 38 + 12 + 12 + 6 + 15;
  static const _archiveChrome = 16 + 16 + 21 + 12 + 8 + 8 + 14 + 6 + 15;

  static double _textWidth(BuildContext context, String text, TextStyle style) {
    final painter = TextPainter(
      text: TextSpan(text: text, style: style),
      textDirection: Directionality.of(context),
      textScaler: MediaQuery.textScalerOf(context),
      maxLines: 1,
    )..layout();
    final width = painter.width;
    painter.dispose();
    return width;
  }

  @override
  Widget build(BuildContext context) {
    final classic = AppUiScope.isClassic(context);
    final scheme = Theme.of(context).colorScheme;
    final palette = HomePalette.of(context);
    final versionStyle = const TextStyle(fontSize: 13);
    final titleStyle = const TextStyle(
      fontSize: 15,
      fontWeight: FontWeight.w600,
    );
    final muted = classic ? palette.muted : scheme.onSurfaceVariant;
    return LayoutBuilder(
      builder: (context, constraints) {
        // Keep the version inline while it and the row title fit; otherwise
        // move it to the subtitle so 320dp / 2× text cannot overflow the row
        // (the trailing row has natural width and cannot shrink).
        final mobile = !isWindowsDesktop;
        final chrome = mobile
            ? 16 + 16 + (classic ? 40 : 20) + 12 + 12 + 8 + 16
            : (classic ? _classicChrome : _archiveChrome);
        final needed =
            chrome +
            _textWidth(context, '当前版本', titleStyle) +
            _textWidth(context, AppBuildInfo.label, versionStyle);
        final inline = constraints.maxWidth >= needed;
        final copyIcon = Icon(
          LucideIcons.copy,
          size: mobile ? 16 : 15,
          color: classic ? palette.muted : scheme.onSurfaceVariant,
        );
        final rows = <Widget>[
          _InfoRow(
            icon: LucideIcons.badge_check,
            title: '当前版本',
            subtitle: inline ? null : AppBuildInfo.label,
            trailing: inline
                ? Row(
                    mainAxisSize: MainAxisSize.min,
                    children: [
                      Text(
                        AppBuildInfo.label,
                        style: TextStyle(fontSize: 13, color: muted),
                      ),
                      SizedBox(width: mobile ? 8 : 6),
                      copyIcon,
                    ],
                  )
                : copyIcon,
            onTap: () => AboutPage._copyVersion(context),
          ),
          _InfoRow(
            icon: LucideIcons.square_arrow_out_up_right,
            title: '检查更新',
            subtitle: '蓝奏云对比版本并获取最新安装包',
            onTap: () => _checkForUpdate(context),
          ),
          _InfoRow(
            icon: LucideIcons.scale,
            title: '开源许可',
            subtitle: 'GPL-3.0 与第三方组件许可',
            onTap: () => showLicensePage(
              context: context,
              applicationName: '梨子阅读',
              applicationVersion: AboutPage.versionText,
              applicationLegalese:
                  '梨子阅读基于 GPL-3.0 协议开源，第三方组件遵循其各自的许可协议。'
                  'Wenku8 Flutter 界面来源与许可文本见 assets/licenses/wenku8。',
            ),
          ),
          // 「源代码」「问题反馈」入口暂时移除，完整代码见
          // about_links_backup/disabled_rows.dart.txt 与桌面《梨子阅读-关于页链接备份.md》，
          // 需要恢复时取消注释并粘贴回本 rows 列表即可。
          // _InfoRow(
          //   icon: LucideIcons.code_xml,
          //   title: '源代码',
          //   subtitle: 'github.com/ch6vip/novel-sound',
          //   onTap: () => _launchExternalUrl(context, 'https://github.com/ch6vip/novel-sound'),
          // ),
          // _InfoRow(
          //   icon: LucideIcons.message_square,
          //   title: '问题反馈',
          //   subtitle: '前往 GitHub Issues 提交',
          //   onTap: () => _launchExternalUrl(context, 'https://github.com/ch6vip/novel-sound/issues'),
          // ),
        ];
        if (classic) return SettingsGroupCard(children: rows);
        if (mobile) {
          return Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              for (var index = 0; index < rows.length; index++) ...[
                if (index > 0)
                  Divider(height: 0, thickness: 0, color: palette.line),
                rows[index],
              ],
            ],
          );
        }
        return ContentPanel(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: rows,
          ),
        );
      },
    );
  }
}

/// Information row: leading icon, title/subtitle and an optional trailing
/// value. The whole row is the tap target.
///
/// Classic renders the pre-#291 `SettingsRow` (soft icon tile, 38dp square);
/// archive keeps the Wenku8 inline row.
class _InfoRow extends StatelessWidget {
  const _InfoRow({
    required this.icon,
    required this.title,
    this.subtitle,
    this.trailing,
    this.onTap,
  });

  final IconData icon;
  final String title;
  final String? subtitle;
  final Widget? trailing;
  final VoidCallback? onTap;

  @override
  Widget build(BuildContext context) {
    final classic = AppUiScope.isClassic(context);
    if (classic || !isWindowsDesktop) {
      return SettingsRow(
        icon: classicSettingsIcon(title, icon),
        iconTile: classic,
        title: title,
        subtitle: subtitle,
        trailing: trailing,
        onTap: onTap,
      );
    }
    final scheme = Theme.of(context).colorScheme;
    final content = Padding(
      padding: const EdgeInsets.symmetric(vertical: 12),
      child: Row(
        children: [
          ArchiveIcon(icon, size: 21),
          const SizedBox(width: 12),
          Expanded(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                AppText(
                  title,
                  style: const TextStyle(fontWeight: FontWeight.w600),
                ),
                if (subtitle != null) ...[
                  const SizedBox(height: 5),
                  AppText(
                    subtitle!,
                    style: TextStyle(
                      fontSize: 12,
                      color: scheme.onSurfaceVariant,
                    ),
                  ),
                ],
              ],
            ),
          ),
          if (trailing != null) ...[const SizedBox(width: 8), trailing!],
          if (onTap != null) ...[
            const SizedBox(width: 8),
            const ArchiveIcon(CupertinoIcons.chevron_right, size: 14),
          ],
        ],
      ),
    );
    if (onTap == null) return content;
    return Semantics(
      button: true,
      child: InkWell(
        borderRadius: BorderRadius.circular(4),
        onTap: onTap,
        child: content,
      ),
    );
  }
}

/// 头部 logo：全幅图片，圆角与投影跟随图版的 15% 板式圆角。
class _AboutLogo extends StatelessWidget {
  const _AboutLogo();

  @override
  Widget build(BuildContext context) {
    final palette = HomePalette.of(context);
    return Center(
      // The bundled logo is full-bleed; 12 of 80 keeps the plate's 15%
      // corner radius so the image and the shadow outline agree.
      child: Container(
        key: const ValueKey('about-logo-plate'),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(12),
          // 墨水屏没有彩色投影可投；留一圈阴影只会糊成一团黑。
          boxShadow: !isWindowsDesktop || palette.eink
              ? null
              : [
                  BoxShadow(
                    color: palette.accentText.withValues(alpha: 0.20),
                    blurRadius: 18,
                    offset: const Offset(0, 6),
                  ),
                ],
        ),
        child: ClipRRect(
          borderRadius: BorderRadius.circular(12),
          child: Image.asset(
            'assets/images/app_logo.png',
            width: 80,
            height: 80,
            // Decode at the display size rather than the whole 384²
            // surface, which would hold ~590 KB in the image cache for a
            // 80dp logo.
            cacheWidth: (80 * MediaQuery.devicePixelRatioOf(context))
                .round()
                .clamp(80, AboutPage._logoPixelWidth),
            fit: BoxFit.contain,
            excludeFromSemantics: true,
          ),
        ),
      ),
    );
  }
}

/// 头部应用名与一行定位副标题。
class _AboutHeading extends StatelessWidget {
  const _AboutHeading();

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Column(
      children: [
        AppText(
          '梨子阅读',
          textAlign: TextAlign.center,
          style: TextStyle(
            fontSize: 22,
            height: 1.25,
            fontWeight: FontWeight.bold,
            letterSpacing: -0.3,
            color: scheme.onSurface,
          ),
        ),
        if (isWindowsDesktop) ...[
          const SizedBox(height: 6),
          AppText(
            '小说 / 短剧 / 漫剧 / 漫画 / 听书聚合客户端',
            textAlign: TextAlign.center,
            style: TextStyle(color: scheme.onSurfaceVariant, fontSize: 13),
          ),
        ],
      ],
    );
  }
}

/// 用外部应用打开 [url]。Android 的包可见性可能让浏览器对 canLaunchUrl
/// 不可见，但仍能处理 ACTION_VIEW，所以这里不做预检查，失败统一走可见提示。
Future<void> _launchExternalUrl(BuildContext context, String url) async {
  final uri = Uri.parse(url);
  var launched = false;
  try {
    launched = await launchUrl(uri, mode: LaunchMode.externalApplication);
  } catch (_) {
    // Report launch failures through the same visible fallback.
  }
  if (!launched && context.mounted) {
    ScaffoldMessenger.of(
      context,
    ).showSnackBar(const SnackBar(content: Text('无法打开链接')));
  }
}

/// 备用下载入口：百度网盘（蓝奏云风控或验证失败时使用）。
const _baiduPanUrl = 'https://pan.baidu.com/s/1dp3OW2r_tYhsibbmsb1IzA?pwd=6666';
const _baiduPanCode = '6666';

/// 按当前客户端类型检查蓝奏云文件夹中的版本：有新版提示并直跳单文件页。
Future<void> _checkForUpdate(BuildContext context) async {
  showDialog<void>(
    context: context,
    barrierDismissible: false,
    builder: (_) => const AlertDialog(
      content: SizedBox(
        width: 240,
        child: Row(
          children: [
            SizedBox(
              width: 20,
              height: 20,
              child: CircularProgressIndicator(strokeWidth: 2),
            ),
            SizedBox(width: 12),
            Expanded(child: Text('正在检查蓝奏云版本…')),
          ],
        ),
      ),
    ),
  );

  LanzouUpdateResult? result;
  Object? failure;
  try {
    result = await LanzouUpdateChecker.check(
      variant: await LanzouUpdateChecker.detectVariant(),
    );
  } catch (error) {
    failure = error;
  }
  if (!context.mounted) return;
  Navigator.of(context).pop();

  if (failure != null) {
    await _showUpdateDialog(
      context,
      title: '检查更新失败',
      message: '$failure\n\n请检查网络后重试。',
    );
    return;
  }
  final info = result!;
  if (info.hasUpdate && info.targetApk != null) {
    final target = info.targetApk!;
    final picked = await showDialog<String>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Text('发现新版本 ${target.version}'),
        content: Text(
          '当前${info.variantLabel}：${info.currentVersion}\n'
          '蓝奏云版本：${target.version}\n'
          '安装包：${target.installName}（${target.size}）\n\n'
          '可直接点「立即更新」通过蓝奏云应用内下载安装；'
          '若网络触发蓝奏云验证，可改用百度网盘下载（提取码：$_baiduPanCode）。',
          style: const TextStyle(height: 1.5),
        ),
        actions: [
          TextButton(
            onPressed: () => Navigator.of(dialogContext).pop('browser'),
            child: const Text('百度网盘'),
          ),
          TextButton(
            onPressed: () => Navigator.of(dialogContext).pop(),
            child: const Text('关闭'),
          ),
          TextButton(
            onPressed: () => Navigator.of(dialogContext).pop('inapp'),
            child: const Text('立即更新'),
          ),
        ],
      ),
    );
    if (!context.mounted) return;
    if (picked == 'browser') {
      await _launchExternalUrl(context, _baiduPanUrl);
    } else if (picked == 'inapp') {
      await _startInAppUpdate(context, target);
    }
    return;
  }
  await _showUpdateDialog(
    context,
    title: '当前已是最新版本',
    message: '当前${info.variantLabel}：${info.currentVersion}\n'
        '${info.targetApk == null ? '蓝奏云文件夹暂未发现${info.variantLabel}安装包' : '蓝奏云最新版本：${info.targetApk!.version}'}',
  );
}

/// 应用内下载对应形态 APK 并调起系统安装器，失败时给浏览器兜底。
Future<void> _startInAppUpdate(BuildContext context, LanzouFile file) async {
  double? progress;
  StateSetter? refreshDialog;
  showDialog<void>(
    context: context,
    barrierDismissible: false,
    builder: (dialogContext) => StatefulBuilder(
      builder: (dialogContext, setState) {
        refreshDialog = setState;
        return AlertDialog(
          content: SizedBox(
            width: 260,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                LinearProgressIndicator(value: progress),
                const SizedBox(height: 14),
                Text(
                  progress == null
                      ? '正在解析下载地址…'
                      : '正在下载 ${file.installName}（${(progress! * 100).round()}%）',
                ),
              ],
            ),
          ),
        );
      },
    ),
  );
  Object? failure;
  try {
    await LanzouDownloadService.downloadAndInstall(
      file,
      onProgress: (value) {
        progress = value;
        refreshDialog?.call(() {});
      },
    );
  } catch (error) {
    failure = error;
  }
  if (!context.mounted) return;
  Navigator.of(context).pop();
  if (failure == null) {
    if (context.mounted) {
      ScaffoldMessenger.of(
        context,
      ).showSnackBar(const SnackBar(content: Text('下载完成，请按提示安装更新')));
    }
    return;
  }
  final reason = failure.toString().contains('PlatformException')
      ? '蓝奏云安全验证未通过或网络异常，请稍后重试。'
      : '$failure';
  await _showUpdateDialog(
    context,
    title: '应用内下载未成功',
    message: '$reason\n\n可改用百度网盘下载（提取码：$_baiduPanCode）；'
        '若系统提示安装权限，请允许「安装未知应用」后重试。',
    actionLabel: '百度网盘',
    actionUrl: _baiduPanUrl,
  );
}

Future<void> _showUpdateDialog(
  BuildContext context, {
  required String title,
  required String message,
  String? actionLabel,
  String? actionUrl,
  String? secondaryLabel,
  String? secondaryUrl,
}) async {
  if (!context.mounted) return;
  await showDialog<void>(
    context: context,
    builder: (dialogContext) => AlertDialog(
      title: Text(title),
      content: Text(message, style: const TextStyle(height: 1.5)),
      actions: [
        if (secondaryLabel != null && secondaryUrl != null)
          TextButton(
            onPressed: () {
              Navigator.of(dialogContext).pop();
              _launchExternalUrl(context, secondaryUrl);
            },
            child: Text(secondaryLabel),
          ),
        TextButton(
          onPressed: () => Navigator.of(dialogContext).pop(),
          child: const Text('关闭'),
        ),
        if (actionLabel != null && actionUrl != null)
          TextButton(
            onPressed: () {
              Navigator.of(dialogContext).pop();
              _launchExternalUrl(context, actionUrl);
            },
            child: Text(actionLabel),
          ),
      ],
    ),
  );
}

/// 手机支持区使用中性底和当前主题强调色；Windows 保留原赞助区配色。
/// v208 移除爱发电入口，只保留微信赞赏（点开弹窗看码）。
class _SupportCard extends StatelessWidget {
  const _SupportCard();

  /// 赞助卡强调色；桌面端沿用原来的紫色系。
  static const _brandColor = Color(0xFF946CE6);

  @override
  Widget build(BuildContext context) {
    final palette = HomePalette.of(context);
    final mobile = !isWindowsDesktop;
    final brand = mobile
        ? palette.accentText
        : (palette.eink ? palette.ink : _brandColor);
    final onBrand = mobile
        ? (palette.dark || palette.eink
              ? palette.canvas
              : Theme.of(context).colorScheme.onPrimary)
        : (palette.eink ? palette.canvas : Colors.white);
    final tint = brand.withValues(
      alpha: palette.eink ? 0.06 : (palette.dark ? 0.20 : 0.10),
    );

    return Material(
      color: mobile ? palette.surface : tint,
      clipBehavior: Clip.antiAlias,
      shape: RoundedRectangleBorder(
        borderRadius: BorderRadius.circular(SettingsGroupCard.radius),
        side: mobile
            ? BorderSide.none
            : BorderSide(color: brand.withValues(alpha: 0.35), width: 0.6),
      ),
      child: Padding(
        padding: const EdgeInsets.fromLTRB(16, 16, 16, 12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            _SupportHeader(brand: brand, onBrand: onBrand),
            const SizedBox(height: 12),
            SizedBox(
              width: double.infinity,
              child: OutlinedButton.icon(
                onPressed: () => AboutPage._showWechatReward(context),
                icon: Icon(LucideIcons.qr_code, size: mobile ? 20 : 18),
                label: const Text('微信赞赏'),
                style: OutlinedButton.styleFrom(
                  foregroundColor: brand,
                  minimumSize: mobile ? const Size(0, 48) : null,
                  side: BorderSide(color: brand.withValues(alpha: 0.55)),
                  padding: const EdgeInsets.symmetric(vertical: 12),
                  shape: RoundedRectangleBorder(
                    borderRadius: BorderRadius.circular(12),
                  ),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

/// 支持卡头部：品牌色图标块 + 标题与一句说明。
class _SupportHeader extends StatelessWidget {
  final Color brand;
  final Color onBrand;

  const _SupportHeader({required this.brand, required this.onBrand});

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    final palette = HomePalette.of(context);
    final mobile = !isWindowsDesktop;
    return Row(
      children: [
        Container(
          width: mobile ? 40 : 38,
          height: mobile ? 40 : 38,
          decoration: BoxDecoration(
            color: mobile ? palette.soft : brand,
            borderRadius: BorderRadius.circular(mobile ? 8 : 10),
          ),
          child: Icon(
            LucideIcons.hand_heart,
            size: 20,
            color: mobile ? brand : onBrand,
          ),
        ),
        const SizedBox(width: 12),
        Expanded(
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                '支持作者',
                style: TextStyle(
                  fontWeight: FontWeight.w600,
                  fontSize: 15,
                  color: mobile ? palette.ink : scheme.onSurface,
                ),
              ),
              if (!mobile) ...[
                const SizedBox(height: 2),
                Text(
                  '如果这个项目对你有帮助，欢迎微信赞赏支持我',
                  style: TextStyle(
                    fontSize: 12.5,
                    color: scheme.onSurfaceVariant,
                  ),
                ),
              ],
            ],
          ),
        ),
      ],
    );
  }
}
