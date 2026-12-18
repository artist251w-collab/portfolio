from django.contrib import admin

from .models import Event


@admin.register(Event)
class EventAdmin(admin.ModelAdmin):
    list_display = ("title", "date", "venue", "is_featured", "created_at")
    list_filter = ("is_featured", "venue", "date")
    search_fields = ("title", "venue", "description")
    prepopulated_fields = {"slug": ("title",)}
    date_hierarchy = "date"
    list_editable = ("is_featured",)
