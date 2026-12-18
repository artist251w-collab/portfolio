"""Views for the Home and About pages."""
from django.shortcuts import render
from django.utils import timezone

from blog.models import Post
from events.models import Event
from team.models import Member


def home(request):
    """Landing page: hero, about snippet, upcoming events, latest news, CTA."""
    now = timezone.now()
    upcoming_events = (
        Event.objects.filter(date__gte=now).order_by("date")[:3]
    )
    recent_posts = Post.objects.filter(is_published=True).order_by("-published_at")[:3]

    context = {
        "upcoming_events": upcoming_events,
        "recent_posts": recent_posts,
        "member_count": Member.objects.count(),
        "event_count": Event.objects.count(),
        "post_count": Post.objects.filter(is_published=True).count(),
    }
    return render(request, "core/home.html", context)


def about(request):
    """Mission, vision and history of the society."""
    members = Member.objects.order_by("order", "name")
    context = {"members": members[:4], "member_count": Member.objects.count()}
    return render(request, "core/about.html", context)


def page_not_found(request, exception=None):
    return render(request, "core/404.html", status=404)


def server_error(request):
    return render(request, "core/500.html", status=500)
