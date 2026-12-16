import 'dart:async';
import 'dart:convert';

import 'package:flutter/material.dart';
import 'package:flutter/services.dart';

import '../../common.dart';
import 'home_page.dart';
import 'settings_page.dart';

/// Remote HP: dua mode dalam satu APK.
/// - Mode HP Rumah: Bagikan / Agen / Pengaturan (+ Izin & Kalibrasi).
/// - Mode Pengendali: kartu HP rumah, tanda aktif, BUKA & SAMBUNG, Tambah HP.
/// Koneksi manual dan Obrolan tidak ditampilkan.
const _channel = MethodChannel('mChannel');

Future<Map<String, dynamic>> remoteHpState() async {
  try {
    final result = await _channel.invokeMethod('remote_hp_get_state');
    if (result is Map) {
      return result.map((k, v) => MapEntry(k.toString(), v));
    }
  } catch (_) {}
  return {};
}

Future<void> _call(String method, [Map<String, dynamic>? args]) async {
  try {
    await _channel.invokeMethod(method, args);
  } catch (_) {}
}

class RemoteHpCard extends StatelessWidget {
  final String? title;
  final List<Widget> children;
  const RemoteHpCard({Key? key, this.title, required this.children})
      : super(key: key);

  @override
  Widget build(BuildContext context) {
    final scheme = Theme.of(context).colorScheme;
    return Container(
      width: double.maxFinite,
      margin: const EdgeInsets.fromLTRB(12, 8, 12, 0),
      padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 10),
      decoration: BoxDecoration(
        color: scheme.surface,
        borderRadius: BorderRadius.circular(14),
        border: Border.all(color: scheme.outlineVariant, width: 0.7),
      ),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          if (title != null)
            Padding(
              padding: const EdgeInsets.only(bottom: 6),
              child: Text(title!,
                  style: const TextStyle(
                      fontSize: 14, fontWeight: FontWeight.bold)),
            ),
          ...children,
        ],
      ),
    );
  }
}

Widget _row(String label, String value, {Color? valueColor}) {
  return Padding(
    padding: const EdgeInsets.symmetric(vertical: 2),
    child: Row(
      children: [
        Expanded(child: Text(label, style: const TextStyle(fontSize: 13))),
        Text(value,
            style: TextStyle(
                fontSize: 13,
                fontWeight: FontWeight.w600,
                color: valueColor)),
      ],
    ),
  );
}

Widget _slimButton(String text, VoidCallback onPressed,
    {bool primary = false}) {
  return Padding(
    padding: const EdgeInsets.only(top: 6),
    child: SizedBox(
      width: double.maxFinite,
      height: 40,
      child: primary
          ? FilledButton(onPressed: onPressed, child: Text(text))
          : OutlinedButton(onPressed: onPressed, child: Text(text)),
    ),
  );
}

/// Pilihan mode pertama kali / ganti mode.
class RemoteHpModePage extends StatelessWidget implements PageShape {
  @override
  final String title = 'Mode';
  @override
  final Widget icon = const Icon(Icons.swap_horiz);
  @override
  final List<Widget> appBarActions = [];

  RemoteHpModePage({Key? key}) : super(key: key);

  Future<void> _choose(String mode) async {
    await _call('remote_hp_set_mode', {'mode': mode});
    HomePage.homeKey.currentState?.refreshPages();
  }

  @override
  Widget build(BuildContext context) {
    return SingleChildScrollView(
      child: Column(
        children: [
          const RemoteHpCard(title: 'HP ini dipakai sebagai apa?', children: [
            Text(
              'Satu aplikasi Remote HP untuk semua HP. Pilih peran HP ini; '
              'bisa diganti lagi di Pengaturan.',
              style: TextStyle(fontSize: 13),
            ),
          ]),
          RemoteHpCard(title: 'Mode HP Rumah', children: [
            const Text(
              'Untuk HP yang ditinggal di rumah (Oppo, Redmi 8, dan lainnya). '
              'Layarnya dibagikan dan agen membangunkan layarnya saat '
              'diperintah dari HP pengendali.',
              style: TextStyle(fontSize: 13),
            ),
            _slimButton('Pilih Mode HP Rumah', () => _choose('home'),
                primary: true),
          ]),
          RemoteHpCard(title: 'Mode Pengendali', children: [
            const Text(
              'Untuk HP yang dibawa. Daftar kartu HP rumah dengan tanda '
              'aktif dan satu tombol BUKA & SAMBUNG.',
              style: TextStyle(fontSize: 13),
            ),
            _slimButton(
                'Pilih Mode Pengendali', () => _choose('controller'),
                primary: true),
          ]),
          const SizedBox(height: 16),
        ],
      ),
    );
  }
}

/// Layar Agen (Mode HP Rumah).
class RemoteHpAgentPage extends StatefulWidget implements PageShape {
  @override
  final String title = 'Agen';
  @override
  final Widget icon = const Icon(Icons.sensors);
  @override
  final List<Widget> appBarActions = [];

  RemoteHpAgentPage({Key? key}) : super(key: key);

  @override
  State<RemoteHpAgentPage> createState() => _RemoteHpAgentPageState();
}

class _RemoteHpAgentPageState extends State<RemoteHpAgentPage> {
  Map<String, dynamic> _state = {};
  Timer? _timer;

  @override
  void initState() {
    super.initState();
    _refresh();
    _timer = Timer.periodic(const Duration(seconds: 5), (_) => _refresh());
  }

  @override
  void dispose() {
    _timer?.cancel();
    super.dispose();
  }

  Future<void> _refresh() async {
    final state = await remoteHpState();
    if (mounted) setState(() => _state = state);
  }

  String get _pairingCode {
    final id = gFFI.serverModel.serverId.text.replaceAll(' ', '');
    final payload = jsonEncode({
      'v': 1,
      'name': 'HP Rumah',
      'id': id,
      'topic': _state['topic'] ?? '',
    });
    return base64Encode(utf8.encode(payload));
  }

  @override
  Widget build(BuildContext context) {
    final enabled = _state['enabled'] == true;
    final ready = _state['ready'] == true;
    final report = (_state['report'] ?? '').toString();
    return SingleChildScrollView(
      child: Column(
        children: [
          RemoteHpCard(title: 'Agen Perintah', children: [
            _row('Pendengar perintah', enabled ? 'Aktif' : 'Jeda',
                valueColor: enabled ? Colors.green : Colors.orange),
            _row('Layanan bagikan layar', ready ? 'Siap' : 'Berhenti',
                valueColor: ready ? Colors.green : Colors.orange),
            _row('Baterai',
                '${_state['battery'] ?? '-'}%${_state['charging'] == true ? ' • Dicas' : ''}'),
            const Text(
              'Kunci sentuhan wajib aktif sebelum layar dibangun. '
              'Batal darurat: ketuk pill 3x. Membuka aplikasi manual '
              'tidak menjalankan rantai apa pun.',
              style: TextStyle(fontSize: 12),
            ),
            _slimButton('Uji Jalankan Rantai', () async {
              await _call('remote_hp_test_chain');
            }, primary: true),
            _slimButton(enabled ? 'Jeda Agen' : 'Lanjutkan Agen', () async {
              await _call('remote_hp_set_enabled', {'enabled': !enabled});
              _refresh();
            }),
          ]),
          RemoteHpCard(title: 'Kode Pasangan HP Ini', children: [
            const Text(
              'Salin kode ini lalu tempel di Tambah HP pada HP pengendali. '
              'Kode ini rahasia, jangan dibagikan ke orang lain.',
              style: TextStyle(fontSize: 12),
            ),
            Padding(
              padding: const EdgeInsets.symmetric(vertical: 6),
              child: SelectableText(_pairingCode,
                  style: const TextStyle(fontSize: 11)),
            ),
            _slimButton('Salin Kode Pasangan', () {
              Clipboard.setData(ClipboardData(text: _pairingCode));
              showToast('Kode pasangan tersalin');
            }),
            _slimButton('Ganti Topik (cabut pengendali lama)', () async {
              await _call('remote_hp_rotate_topic');
              _refresh();
              showToast('Topik diganti, kode pasangan baru dibuat');
            }),
          ]),
          RemoteHpCard(title: 'Laporan Rantai Terakhir', children: [
            Text(report.isEmpty ? 'Belum ada rantai yang berjalan.' : report,
                style: const TextStyle(fontSize: 12)),
          ]),
          const SizedBox(height: 16),
        ],
      ),
    );
  }
}

/// Layar Pengendali: kartu HP rumah.
class RemoteHpControllerPage extends StatefulWidget implements PageShape {
  @override
  final String title = 'HP Rumah';
  @override
  final Widget icon = const Icon(Icons.phone_android);
  @override
  final List<Widget> appBarActions = [];

  RemoteHpControllerPage({Key? key}) : super(key: key);

  @override
  State<RemoteHpControllerPage> createState() =>
      _RemoteHpControllerPageState();
}

class _RemoteHpControllerPageState extends State<RemoteHpControllerPage> {
  List<dynamic> _phones = [];
  final Map<String, Map<String, dynamic>?> _status = {};
  Timer? _timer;
  bool _loading = true;

  @override
  void initState() {
    super.initState();
    _refresh();
    _timer = Timer.periodic(const Duration(seconds: 30), (_) => _refresh());
  }

  @override
  void dispose() {
    _timer?.cancel();
    super.dispose();
  }

  Future<void> _refresh() async {
    final state = await remoteHpState();
    List<dynamic> phones = [];
    try {
      phones = jsonDecode((state['phones'] ?? '[]').toString()) as List;
    } catch (_) {}
    if (!mounted) return;
    setState(() {
      _phones = phones;
      _loading = false;
    });
    for (final phone in phones) {
      final topic = (phone as Map)['topic']?.toString() ?? '';
      if (topic.isEmpty) continue;
      try {
        final raw = await _channel
            .invokeMethod('remote_hp_fetch_status', {'topic': topic});
        Map<String, dynamic>? parsed;
        if (raw is String && raw.isNotEmpty) {
          parsed = (jsonDecode(raw) as Map)
              .map((k, v) => MapEntry(k.toString(), v));
        }
        if (mounted) setState(() => _status[topic] = parsed);
      } catch (_) {}
    }
  }

  ({Color color, String label}) _sign(Map<String, dynamic>? status) {
    if (status == null) {
      return (color: Colors.grey, label: 'Tidak terlihat');
    }
    final ts = (status['ts'] as num?)?.toInt() ?? 0;
    final age = DateTime.now().millisecondsSinceEpoch ~/ 1000 - ts;
    if (age > 300) {
      final minutes = age ~/ 60;
      return (
        color: Colors.grey,
        label: minutes < 60
            ? 'Terakhir terlihat $minutes mnt lalu'
            : 'Terakhir terlihat ${minutes ~/ 60} jam lalu'
      );
    }
    if (status['input'] != true || status['overlay'] != true) {
      return (color: Colors.red, label: 'Izin bermasalah di HP rumah');
    }
    if (status['ready'] == true) {
      return (color: Colors.green, label: 'Aktif • layanan siap');
    }
    return (color: Colors.amber, label: 'Agen aktif • layanan berhenti');
  }

  Future<void> _openAndConnect(Map phone) async {
    final name = phone['name']?.toString() ?? 'HP Rumah';
    final id = phone['id']?.toString() ?? '';
    final topic = phone['topic']?.toString() ?? '';
    if (id.isEmpty) return;
    await _call('remote_hp_add_history', {'text': 'BUKA & SAMBUNG: $name'});
    var sent = false;
    try {
      sent = await _channel.invokeMethod(
              'remote_hp_publish', {'topic': topic, 'message': 'BUKA'}) ==
          true;
    } catch (_) {}
    if (!mounted) return;
    if (!sent) {
      showToast('Perintah tidak terkirim, periksa internet');
      return;
    }
    // Layar menyiapkan: tulisan tahap mengikuti kabar nyata HP rumah,
    // hanya tombol Batal. Kabar lama sebelum perintah ini tidak dipakai.
    var cancelled = false;
    var stageText = 'Perintah terkirim, menunggu HP rumah...';
    final commandAt = DateTime.now().millisecondsSinceEpoch ~/ 1000;
    StateSetter? dialogSetState;
    showDialog(
      context: context,
      barrierDismissible: false,
      builder: (dialogContext) => StatefulBuilder(
        builder: (context, setDialogState) {
          dialogSetState = setDialogState;
          return AlertDialog(
            title: Text('Menyiapkan $name'),
            content: Row(
              children: [
                const CircularProgressIndicator(),
                const SizedBox(width: 16),
                Expanded(child: Text(stageText)),
              ],
            ),
            actions: [
              TextButton(
                onPressed: () {
                  cancelled = true;
                  Navigator.of(dialogContext).pop();
                },
                child: const Text('Batal'),
              ),
            ],
          );
        },
      ),
    );
    var ready = false;
    String? failure;
    for (var i = 0; i < 120 && !cancelled; i++) {
      await Future.delayed(const Duration(seconds: 1));
      try {
        final raw = await _channel.invokeMethod(
            'remote_hp_fetch_status', {'topic': topic, 'since': 600});
        if (raw is String && raw.isNotEmpty) {
          final status = jsonDecode(raw) as Map;
          final ts = (status['ts'] as num?)?.toInt() ?? 0;
          if (ts >= commandAt - 2) {
            final stage = status['stage']?.toString() ?? '';
            final result = status['result']?.toString() ?? '';
            if (stage.isNotEmpty && stage != stageText) {
              stageText = stage;
              dialogSetState?.call(() {});
            }
            if (result.startsWith('GAGAL')) {
              failure = result;
              break;
            }
            if (status['ready'] == true) {
              ready = true;
              break;
            }
          }
        }
      } catch (_) {}
    }
    if (!mounted) return;
    if (!cancelled) Navigator.of(context).pop();
    if (cancelled) return;
    String? password;
    try {
      password = await _channel
          .invokeMethod('remote_hp_phone_password', {'id': id}) as String?;
    } catch (_) {}
    if (failure != null) {
      showToast(failure);
      _refresh();
      return;
    }
    if (!ready) {
      showToast('HP rumah belum memberi kabar siap dalam 120 detik, '
          'tetap mencoba menyambung');
    }
    connect(context, id,
        password: (password == null || password.isEmpty) ? null : password);
  }

  Future<void> _removePhone(Map phone) async {
    final name = phone['name']?.toString() ?? 'HP Rumah';
    final choice = await showDialog<String>(
      context: context,
      builder: (dialogContext) => AlertDialog(
        title: Text('Cabut $name?'),
        content: const Text(
            'HP ini hilang dari daftar. Pilihan cabut akses juga '
            'mematikan topik perintah lamanya di HP rumah.'),
        actions: [
          TextButton(
              onPressed: () => Navigator.pop(dialogContext),
              child: const Text('Batal')),
          TextButton(
              onPressed: () => Navigator.pop(dialogContext, 'list'),
              child: const Text('Hapus dari daftar')),
          FilledButton(
              onPressed: () => Navigator.pop(dialogContext, 'revoke'),
              child: const Text('Cabut akses')),
        ],
      ),
    );
    if (choice == null) return;
    await _call('remote_hp_remove_phone',
        {'id': phone['id']?.toString() ?? '', 'revoke': choice == 'revoke'});
    _refresh();
  }

  @override
  Widget build(BuildContext context) {
    return SingleChildScrollView(
      child: Column(
        children: [
          if (_loading)
            const Padding(
              padding: EdgeInsets.all(24),
              child: CircularProgressIndicator(),
            )
          else if (_phones.isEmpty)
            const RemoteHpCard(title: 'Belum ada HP rumah', children: [
              Text(
                'Ketuk Tambah HP, pasang Remote HP yang sama di HP rumah, '
                'pilih Mode HP Rumah, lalu tempel kode pasangannya di sini. '
                'Tidak perlu build baru untuk menambah HP.',
                style: TextStyle(fontSize: 13),
              ),
            ]),
          for (final rawPhone in _phones)
            Builder(builder: (context) {
              final phone = rawPhone as Map;
              final topic = phone['topic']?.toString() ?? '';
              final status = _status[topic];
              final sign = _sign(status);
              final battery = status?['battery'];
              return RemoteHpCard(children: [
                Row(
                  children: [
                    Container(
                      width: 11,
                      height: 11,
                      decoration: BoxDecoration(
                          color: sign.color, shape: BoxShape.circle),
                    ),
                    const SizedBox(width: 8),
                    Expanded(
                      child: Text(phone['name']?.toString() ?? 'HP Rumah',
                          style: const TextStyle(
                              fontSize: 15, fontWeight: FontWeight.bold)),
                    ),
                    IconButton(
                      icon: const Icon(Icons.more_vert, size: 20),
                      onPressed: () => _removePhone(phone),
                    ),
                  ],
                ),
                Text(sign.label, style: const TextStyle(fontSize: 12)),
                if (battery != null && battery != -1)
                  Text(
                      'Baterai $battery%${status?['charging'] == true ? ' • Dicas' : ''}',
                      style: const TextStyle(fontSize: 12)),
                _slimButton('BUKA & SAMBUNG', () => _openAndConnect(phone),
                    primary: true),
              ]);
            }),
          RemoteHpCard(children: [
            _slimButton('+ Tambah HP', () async {
              await Navigator.of(context).push(MaterialPageRoute(
                  builder: (_) => const RemoteHpAddPhonePage()));
              _refresh();
            }, primary: true),
          ]),
          const SizedBox(height: 16),
        ],
      ),
    );
  }
}

/// Tambah HP rumah: tempel kode pasangan atau isi manual.
class RemoteHpAddPhonePage extends StatefulWidget {
  const RemoteHpAddPhonePage({Key? key}) : super(key: key);

  @override
  State<RemoteHpAddPhonePage> createState() => _RemoteHpAddPhonePageState();
}

class _RemoteHpAddPhonePageState extends State<RemoteHpAddPhonePage> {
  final _code = TextEditingController();
  final _name = TextEditingController();
  final _id = TextEditingController();
  final _topic = TextEditingController();
  final _password = TextEditingController();

  void _applyCode() {
    try {
      final decoded =
          jsonDecode(utf8.decode(base64Decode(_code.text.trim()))) as Map;
      setState(() {
        _name.text = decoded['name']?.toString() ?? _name.text;
        _id.text = decoded['id']?.toString() ?? '';
        _topic.text = decoded['topic']?.toString() ?? '';
      });
      showToast('Kode pasangan terbaca');
    } catch (_) {
      showToast('Kode pasangan tidak terbaca');
    }
  }

  Future<void> _save() async {
    if (_id.text.trim().isEmpty || _topic.text.trim().isEmpty) {
      showToast('ID dan topik wajib terisi');
      return;
    }
    await _call('remote_hp_add_phone', {
      'name': _name.text.trim().isEmpty ? 'HP Rumah' : _name.text.trim(),
      'id': _id.text.trim().replaceAll(' ', ''),
      'topic': _topic.text.trim(),
      'password': _password.text,
    });
    if (mounted) Navigator.of(context).pop();
  }

  Widget _field(String label, TextEditingController controller,
      {bool obscure = false}) {
    return Padding(
      padding: const EdgeInsets.only(top: 8),
      child: TextField(
        controller: controller,
        obscureText: obscure,
        decoration: InputDecoration(
          labelText: label,
          isDense: true,
          border: const OutlineInputBorder(),
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Tambah HP', style: TextStyle(fontSize: 15))),
      body: SingleChildScrollView(
        child: Column(
          children: [
            RemoteHpCard(title: '1. Pasang di HP rumah', children: [
              const Text(
                'Pasang APK Remote HP yang sama, pilih Mode HP Rumah, '
                'nyalakan izin wajib sekali, lalu salin kode pasangan '
                'dari layar Agen.',
                style: TextStyle(fontSize: 13),
              ),
            ]),
            RemoteHpCard(title: '2. Tempel kode pasangan', children: [
              _field('Kode pasangan', _code),
              _slimButton('Baca Kode', _applyCode),
            ]),
            RemoteHpCard(title: '3. Periksa & simpan', children: [
              _field('Nama HP', _name),
              _field('ID Remote HP', _id),
              _field('Topik perintah', _topic),
              _field('Kata sandi permanen HP rumah', _password,
                  obscure: true),
              _slimButton('Simpan HP', _save, primary: true),
            ]),
            const SizedBox(height: 16),
          ],
        ),
      ),
    );
  }
}

/// Pengaturan ramping Remote HP (kedua mode).
class RemoteHpSettingsPage extends StatefulWidget implements PageShape {
  @override
  final String title = 'Pengaturan';
  @override
  final Widget icon = const Icon(Icons.settings);
  @override
  final List<Widget> appBarActions = [];

  RemoteHpSettingsPage({Key? key}) : super(key: key);

  @override
  State<RemoteHpSettingsPage> createState() => _RemoteHpSettingsPageState();
}

class _RemoteHpSettingsPageState extends State<RemoteHpSettingsPage> {
  Map<String, dynamic> _state = {};
  ThemeMode _themeMode = MyTheme.getThemeModePreference();

  @override
  void initState() {
    super.initState();
    _refresh();
  }

  Future<void> _refresh() async {
    final state = await remoteHpState();
    if (mounted) setState(() => _state = state);
  }

  bool get _isHome => _state['mode'] != 'controller';

  Widget _checkRow(String label, bool ok, String fixKind) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 2),
      child: Row(
        children: [
          Icon(ok ? Icons.check_circle : Icons.error,
              size: 18, color: ok ? Colors.green : Colors.red),
          const SizedBox(width: 8),
          Expanded(child: Text(label, style: const TextStyle(fontSize: 13))),
          if (!ok)
            TextButton(
              onPressed: () async {
                await _call('remote_hp_open_settings', {'kind': fixKind});
              },
              child: const Text('Nyalakan'),
            ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final history = (_state['history'] ?? '').toString();
    return SingleChildScrollView(
      child: Column(
        children: [
          RemoteHpCard(title: 'Tema & Tampilan', children: [
            SegmentedButton<ThemeMode>(
              segments: const [
                ButtonSegment(value: ThemeMode.system, label: Text('Sistem')),
                ButtonSegment(value: ThemeMode.light, label: Text('Terang')),
                ButtonSegment(value: ThemeMode.dark, label: Text('Gelap')),
              ],
              selected: {_themeMode},
              onSelectionChanged: (selection) async {
                final mode = selection.first;
                setState(() => _themeMode = mode);
                await MyTheme.changeDarkMode(mode);
              },
            ),
          ]),
          RemoteHpCard(title: 'Mode Aplikasi', children: [
            _row('Mode sekarang',
                _isHome ? 'Mode HP Rumah' : 'Mode Pengendali'),
            _slimButton(
                _isHome ? 'Ganti ke Mode Pengendali' : 'Ganti ke Mode HP Rumah',
                () async {
              await _call('remote_hp_set_mode',
                  {'mode': _isHome ? 'controller' : 'home'});
              HomePage.homeKey.currentState?.refreshPages();
            }),
          ]),
          if (_isHome)
            RemoteHpCard(title: 'Izin & Kalibrasi', children: [
              _checkRow('Tampil di atas aplikasi (kunci sentuhan)',
                  _state['overlay'] == true, 'overlay'),
              _checkRow('Kontrol Input (aksesibilitas)',
                  _state['input'] == true, 'accessibility'),
              _checkRow('Titik kalibrasi cadangan',
                  _state['calib'] == true, 'app'),
              _slimButton('Buka Layar Agen & Kalibrasi', () async {
                await _call('remote_hp_open_agent');
              }),
              _slimButton('Baterai Tanpa Batas', () async {
                await _call(
                    'remote_hp_open_settings', {'kind': 'battery'});
              }),
              _slimButton('Pengaturan Aplikasi (Autostart)', () async {
                await _call('remote_hp_open_settings', {'kind': 'app'});
              }),
            ]),
          if (_isHome)
            RemoteHpCard(title: 'Cek Kesiapan', children: [
              _checkRow('Agen mendengarkan', _state['enabled'] == true, 'app'),
              _checkRow('Kunci sentuhan siap', _state['overlay'] == true,
                  'overlay'),
              _checkRow('Kontrol Input menyala', _state['input'] == true,
                  'accessibility'),
              _checkRow('Titik kalibrasi cadangan ada',
                  _state['calib'] == true, 'app'),
              _row('Baterai',
                  '${_state['battery'] ?? '-'}%${_state['charging'] == true ? ' • Dicas' : ''}'),
              _slimButton('Periksa Ulang', _refresh),
            ]),
          RemoteHpCard(title: 'Riwayat Sambungan', children: [
            Text(history.isEmpty ? 'Belum ada riwayat.' : history,
                style: const TextStyle(fontSize: 12)),
          ]),
          RemoteHpCard(children: [
            _slimButton('Pengaturan Lanjutan', () {
              Navigator.of(context).push(
                  MaterialPageRoute(builder: (_) => SettingsPage()));
            }),
          ]),
          const SizedBox(height: 16),
        ],
      ),
    );
  }
}
