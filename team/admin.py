from django.contrib import admin

from .models import Member


@admin.register(Member)
class MemberAdmin(admin.ModelAdmin):
    list_display = ("name", "role", "order", "email")
    list_filter = ("role",)
    search_fields = ("name", "role", "bio")
    list_editable = ("order",)
