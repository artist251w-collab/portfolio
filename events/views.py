"""Event list and detail views."""
from django.shortcuts import get_object_or_404, render
from django.utils import timezone

from .models import Event


def event_list(request):
    now = timezone.now()
    upcoming = Event.objects.filter(date__gte=now).order_by("date")
    past = Event.objects.filter(date__lt=now).order_by("-date")
    return render(
        request,
        "events/event_list.html",
        {"upcoming": upcoming, "past": past},
    )


def event_detail(request, slug):
    event = get_object_or_404(Event, slug=slug)
    related = (
        Event.objects.exclude(pk=event.pk).filter(date__gte=timezone.now())[:3]
    )
    return render(
        request,
        "events/event_detail.html",
        {"event": event, "related": related},
    )
