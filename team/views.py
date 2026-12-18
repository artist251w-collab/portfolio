from django.shortcuts import render

from .models import Member


def team_list(request):
    members = Member.objects.order_by("order", "name")
    return render(request, "team/team_list.html", {"members": members})
