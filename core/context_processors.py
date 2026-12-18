"""Site-wide template context (brand name, contact details, social links)."""

SITE = {
    "name": "Society of Computer Science",
    "short_name": "SoCS",
    "tagline": "Learn. Build. Lead.",
    "email": "society.cs@example.edu",
    "phone": "+91 98765 43210",
    "address": "Room 204, Computer Science Building, Example University",
    "meeting_time": "Fridays, 5:00 PM — 6:30 PM",
    "social": {
        "github": "https://github.com/",
        "linkedin": "https://www.linkedin.com/",
        "twitter": "https://twitter.com/",
        "instagram": "https://www.instagram.com/",
    },
}


def site_settings(request):
    return {"SITE": SITE}
