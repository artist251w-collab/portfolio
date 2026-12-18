/* Society of Computer Science — site interactions */
(function () {
  "use strict";

  // 1) Navbar shadow on scroll
  const navbar = document.getElementById("siteNavbar");
  const onScroll = () => {
    if (!navbar) return;
    navbar.classList.toggle("scrolled", window.scrollY > 24);
  };
  window.addEventListener("scroll", onScroll, { passive: true });
  onScroll();

  // 2) Footer year
  const yearEl = document.getElementById("currentYear");
  if (yearEl) yearEl.textContent = new Date().getFullYear();

  // 3) Reveal-on-scroll animations
  const revealEls = document.querySelectorAll(".reveal");
  if ("IntersectionObserver" in window && revealEls.length) {
    const io = new IntersectionObserver(
      (entries) => {
        entries.forEach((entry) => {
          if (entry.isIntersecting) {
            entry.target.classList.add("visible");
            io.unobserve(entry.target);
          }
        });
      },
      { threshold: 0.15 }
    );
    revealEls.forEach((el) => io.observe(el));
  } else {
    revealEls.forEach((el) => el.classList.add("visible"));
  }

  // 4) Auto-dismiss flash messages after 6 seconds
  document.querySelectorAll(".alert-dismissible").forEach((alert) => {
    window.setTimeout(() => {
      try {
        const bsAlert = bootstrap.Alert.getOrCreateInstance(alert);
        bsAlert.close();
      } catch (e) {
        /* bootstrap not loaded — ignore */
      }
    }, 6000);
  });

  // 5) Close the mobile menu after tapping a link
  const navCollapse = document.getElementById("mainNav");
  if (navCollapse) {
    navCollapse.querySelectorAll(".nav-link, .btn").forEach((link) => {
      link.addEventListener("click", () => {
        const instance = bootstrap.Collapse.getInstance(navCollapse);
        if (instance && navCollapse.classList.contains("show")) {
          instance.hide();
        }
      });
    });
  }
})();
