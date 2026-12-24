#pragma once
#include <flutter_linux/flutter_linux.h>
#include <gtk/gtk.h>
G_BEGIN_DECLS
typedef struct PeareadLinuxBridge PeareadLinuxBridge;
// Call on GTK main thread after the view has a messenger. Free before engine
// teardown.
PeareadLinuxBridge *pearead_linux_bridge_new(FlBinaryMessenger *, GtkWindow *);
void pearead_linux_bridge_free(PeareadLinuxBridge *);
G_END_DECLS
