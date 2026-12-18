from django.db import models
from django.urls import reverse


class Member(models.Model):
    """A member of the society's core team / cabinet."""

    ROLE_CHOICES = [
        ("President", "President"),
        ("Vice President", "Vice President"),
        ("Secretary", "Secretary"),
        ("Treasurer", "Treasurer"),
        ("Technical Head", "Technical Head"),
        ("Events Head", "Events Head"),
        ("Design Head", "Design Head"),
        ("Outreach Head", "Outreach Head"),
        ("Member", "Member"),
    ]

    name = models.CharField(max_length=120)
    role = models.CharField(max_length=60, choices=ROLE_CHOICES)
    photo = models.ImageField(upload_to="team/", blank=True, null=True)
    bio = models.TextField(blank=True)
    email = models.EmailField(blank=True)
    github_url = models.URLField(blank=True)
    linkedin_url = models.URLField(blank=True)
    order = models.PositiveIntegerField(default=0, help_text="Display order (lower first)")
    joined = models.DateField(auto_now_add=True)

    class Meta:
        ordering = ["order", "name"]
        verbose_name = "Team member"
        verbose_name_plural = "Team members"

    def __str__(self):
        return f"{self.name} — {self.role}"

    def get_absolute_url(self):
        return reverse("team:list")

    @property
    def initials(self):
        parts = self.name.split()
        return "".join(p[0].upper() for p in parts[:2])
