"""Root URL configuration for the Society of Computer Science website."""
from django.conf import settings
from django.conf.urls.static import static
from django.contrib import admin
from django.urls import include, path

# Branded admin panel
admin.site.site_header = "Society of Computer Science — Administration"
admin.site.site_title = "SoCS Admin"
admin.site.index_title = "Site administration"

urlpatterns = [
    path("admin/", admin.site.urls),
    path("", include("core.urls")),        # Home, About
    path("events/", include("events.urls")),
    path("team/", include("team.urls")),
    path("blog/", include("blog.urls")),
    path("contact/", include("contact.urls")),
]

# Serve uploaded media (photos, cover images) during development
if settings.DEBUG:
    urlpatterns += static(settings.MEDIA_URL, document_root=settings.MEDIA_ROOT)

handler404 = "core.views.page_not_found"
handler500 = "core.views.server_error"
